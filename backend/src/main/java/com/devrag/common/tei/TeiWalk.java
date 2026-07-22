package com.devrag.common.tei;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.jspecify.annotations.Nullable;

/**
 * Mutable single-pass StAX parse state for one Folger play, driven by {@link TeiPlayReader}. Each
 * element is handled by a named method — the method name is the "what" the old inline stanza needed
 * a comment for.
 */
final class TeiWalk {

    private static final String XML_NS = XMLConstants.XML_NS_URI;

    private final List<TeiNode> nodes = new ArrayList<>();
    private final Map<String, String> cast = new HashMap<>();
    @Nullable private String title;
    @Nullable private String act;
    @Nullable private String scene;
    @Nullable private String personId; // current <person> in the cast list

    private boolean inSp;
    private boolean inSpeaker;
    @Nullable private String spId;
    @Nullable private String spWho;
    @Nullable private Integer spFtln;
    @Nullable private String spLoc;
    private final StringBuilder spText = new StringBuilder();
    private final List<RawLine> spLines = new ArrayList<>(); // raw offsets, shifted at </sp>

    private boolean inStage;
    @Nullable private String stageId;
    private final StringBuilder stageText = new StringBuilder();

    private boolean inLeaf; // immediately inside a <w>/<c>/<pc> whose text we keep

    void accept(XMLStreamReader r, int event) throws XMLStreamException {
        switch (event) {
            case XMLStreamConstants.START_ELEMENT -> startElement(r);
            case XMLStreamConstants.CHARACTERS -> appendLeafText(r);
            case XMLStreamConstants.END_ELEMENT -> endElement(r);
            default -> {
                // other StAX events carry nothing we keep
            }
        }
    }

    TeiPlay toPlay() {
        return new TeiPlay(title, cast, nodes);
    }

    private void startElement(XMLStreamReader r) throws XMLStreamException {
        switch (r.getLocalName()) {
            case "title" -> captureTitle(r);
            case "person" -> personId = xmlId(r);
            case "name" -> captureCastName(r);
            case "div1" -> act = nOf(r, "act", act);
            case "div2" -> scene = nOf(r, "scene", scene);
            case "div" -> divActScene(r);
            case "sp" -> beginSpeech(r);
            case "speaker" -> inSpeaker = true;
            case "milestone" -> milestone(r);
            case "stage" -> beginStage(r);
            case "w", "c", "pc" -> inLeaf = (inSp && !inSpeaker) || inStage;
            default -> {
                // structural element; nothing to capture
            }
        }
    }

    private void endElement(XMLStreamReader r) {
        switch (r.getLocalName()) {
            case "w", "c", "pc" -> inLeaf = false;
            case "speaker" -> inSpeaker = false;
            case "person" -> personId = null;
            case "sp" -> endSpeech();
            case "stage" -> endStage();
            default -> {
                // structural
            }
        }
    }

    private void appendLeafText(XMLStreamReader r) {
        if (inLeaf) {
            (inStage ? stageText : spText).append(r.getText());
        }
    }

    private void captureTitle(XMLStreamReader r) throws XMLStreamException {
        if (title == null) { // first <title> wins
            title = r.getElementText().strip();
        }
    }

    private void captureCastName(XMLStreamReader r) throws XMLStreamException {
        if (personId != null && !cast.containsKey(personId)) {
            cast.put(personId, r.getElementText().strip());
        }
    }

    private void divActScene(XMLStreamReader r) {
        var type = attr(r, "type");
        if ("act".equals(type)) {
            act = attr(r, "n");
        } else if ("scene".equals(type)) {
            scene = attr(r, "n");
        }
    }

    private void beginSpeech(XMLStreamReader r) {
        inSp = true;
        inSpeaker = false;
        spId = xmlId(r);
        spWho = attr(r, "who");
        spFtln = null;
        spLoc = null;
        spText.setLength(0);
        spLines.clear();
    }

    private void milestone(XMLStreamReader r) {
        if (!inSp || !"ftln".equals(attr(r, "unit"))) {
            return;
        }
        var n = attr(r, "n"); // act.scene.line, e.g. "3.1.64"
        if (spFtln == null) { // first milestone = the speech head
            spFtln = parseFtln(xmlId(r));
            spLoc = n;
        }
        if (n != null) {
            spLines.add(new RawLine(spText.length(), n));
        }
    }

    private void beginStage(XMLStreamReader r) {
        if (!inSp) {
            inStage = true;
            stageId = xmlId(r);
            stageText.setLength(0);
        }
    }

    private void endSpeech() {
        var raw = spText.toString();
        nodes.add(
                new TeiSpeech(
                        spId, spWho, spFtln, spLoc, act, scene, raw.strip(), shiftedLines(raw)));
        inSp = false;
    }

    private void endStage() {
        if (inStage) {
            nodes.add(new TeiStage(stageId, act, scene, stageText.toString().strip()));
            inStage = false;
        }
    }

    /** Shift each raw offset left by the leading whitespace {@code strip()} removed (clamp 0). */
    private List<TeiLine> shiftedLines(String raw) {
        int lead = raw.length() - raw.stripLeading().length();
        var out = new ArrayList<TeiLine>(spLines.size());
        for (var rl : spLines) {
            out.add(new TeiLine(Math.max(0, rl.offset() - lead), rl.locator()));
        }
        return List.copyOf(out);
    }

    private static @Nullable Integer parseFtln(@Nullable String xmlId) {
        if (xmlId == null) {
            return null;
        }
        int dash = xmlId.lastIndexOf('-');
        try {
            return Integer.parseInt(dash >= 0 ? xmlId.substring(dash + 1) : xmlId);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static @Nullable String nOf(XMLStreamReader r, String type, @Nullable String cur) {
        return type.equals(attr(r, "type")) ? attr(r, "n") : cur;
    }

    private static @Nullable String attr(XMLStreamReader r, String local) {
        return r.getAttributeValue(null, local);
    }

    private static @Nullable String xmlId(XMLStreamReader r) {
        return r.getAttributeValue(XML_NS, "id");
    }

    private record RawLine(int offset, String locator) {}
}
