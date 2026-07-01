package com.devrag.ingestion;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.jspecify.annotations.Nullable;

/**
 * Streaming StAX parser for a Folger Digital Texts TEI play (namespace-aware via {@code
 * getLocalName}; no regex). One {@link RawCorpusDocument} per {@code <sp>} speech, plus standalone
 * {@code <stage>} directions. Source-level metadata only — the {@code Chunker} stamps chunk ids.
 *
 * <p>Real TEI shape (verified against {@code Ham.xml}): acts are {@code <div1 type="act" n>},
 * scenes {@code <div2 type="scene" n>}; a speech is {@code <sp who="#Hamlet_Ham">} whose dialogue
 * lives in {@code <w>}/{@code <c>}/{@code <pc>} leaves under {@code <ab>}, prefixed by the speech's
 * first {@code <milestone unit="ftln" xml:id="ftln-NNNN">} (the citable Folger Through Line
 * Number). The {@code <speaker>} label is excluded from the dialogue, and only text directly inside
 * a leaf is captured (inter-element formatting whitespace is not). Character display names come
 * from the header cast list ({@code <person xml:id><persName><name>}).
 *
 * <p>{@code file_path} is {@code <playFile>#<spId>} — unique per speech, since the deterministic
 * point id is {@code file_path:chunkIndex} (a play-wide {@code file_path} would collide across
 * speeches).
 */
final class FolgerTeiParser {

    private static final String XML_NS = XMLConstants.XML_NS_URI;
    private static final String FOLGER_WORKS = "https://www.folger.edu/explore/shakespeares-works/";

    List<RawCorpusDocument> parse(InputStream in, String playFile) {
        try {
            return doParse(in, playFile);
        } catch (XMLStreamException e) {
            throw new IllegalStateException("Failed to parse Folger TEI " + playFile, e);
        }
    }

    private List<RawCorpusDocument> doParse(InputStream in, String playFile)
            throws XMLStreamException {
        XMLStreamReader r = newReader(in);

        List<RawCorpusDocument> docs = new ArrayList<>();
        Map<String, String> cast = new HashMap<>();
        String play = playFile;
        boolean titleCaptured = false;
        @Nullable String act = null;
        @Nullable String scene = null;
        @Nullable String personId = null; // current <person> in the cast list

        // current <sp>
        boolean inSp = false;
        boolean inSpeaker = false;
        @Nullable String spId = null;
        @Nullable String spWho = null;
        @Nullable Integer spFtln = null;
        @Nullable String spLoc = null;
        StringBuilder spText = new StringBuilder();
        // Per-line index "off:a.s.l;off:a.s.l;…" — each line's start offset into spText + its
        // locator, for a query-time lookup from a quoted phrase's offset to its exact line.
        StringBuilder spLineIndex = new StringBuilder();

        // current standalone <stage>
        boolean inStage = false;
        @Nullable String stageId = null;
        StringBuilder stageText = new StringBuilder();

        boolean inLeaf = false; // immediately inside a <w>/<c>/<pc> whose text we keep

        while (r.hasNext()) {
            int event = r.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                String name = r.getLocalName();
                switch (name) {
                    case "title" -> {
                        if (!titleCaptured) {
                            play = r.getElementText().strip();
                            titleCaptured = true;
                        }
                    }
                    case "person" -> personId = xmlId(r);
                    case "name" -> {
                        if (personId != null && !cast.containsKey(personId)) {
                            cast.put(personId, r.getElementText().strip());
                        }
                    }
                    case "div1" -> act = nOf(r, "act", act);
                    case "div2" -> scene = nOf(r, "scene", scene);
                    case "div" -> {
                        String type = attr(r, "type");
                        if ("act".equals(type)) {
                            act = attr(r, "n");
                        } else if ("scene".equals(type)) {
                            scene = attr(r, "n");
                        }
                    }
                    case "sp" -> {
                        inSp = true;
                        inSpeaker = false;
                        spId = xmlId(r);
                        spWho = attr(r, "who");
                        spFtln = null;
                        spLoc = null;
                        spText.setLength(0);
                        spLineIndex.setLength(0);
                    }
                    case "speaker" -> inSpeaker = true;
                    case "milestone" -> {
                        if (inSp && "ftln".equals(attr(r, "unit"))) {
                            String n = attr(r, "n"); // act.scene.line, e.g. "3.1.64"
                            if (spFtln == null) { // first milestone = the speech head
                                spFtln = parseFtln(xmlId(r));
                                spLoc = n;
                            }
                            if (n != null) {
                                if (!spLineIndex.isEmpty()) {
                                    spLineIndex.append(';');
                                }
                                spLineIndex.append(spText.length()).append(':').append(n);
                            }
                        }
                    }
                    case "stage" -> {
                        if (!inSp) {
                            inStage = true;
                            stageId = xmlId(r);
                            stageText.setLength(0);
                        }
                    }
                    case "w", "c", "pc" -> inLeaf = (inSp && !inSpeaker) || inStage;
                    default -> {
                        // structural element; nothing to capture
                    }
                }
            } else if (event == XMLStreamConstants.CHARACTERS && inLeaf) {
                (inStage ? stageText : spText).append(r.getText());
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                switch (r.getLocalName()) {
                    case "w", "c", "pc" -> inLeaf = false;
                    case "speaker" -> inSpeaker = false;
                    case "person" -> personId = null;
                    case "sp" -> {
                        emitSpeech(
                                docs,
                                playFile,
                                play,
                                spId,
                                spWho,
                                spFtln,
                                spLoc,
                                act,
                                scene,
                                spText,
                                spLineIndex,
                                cast);
                        inSp = false;
                    }
                    case "stage" -> {
                        if (inStage) {
                            emitStage(docs, playFile, play, stageId, act, scene, stageText);
                            inStage = false;
                        }
                    }
                    default -> {
                        // nothing
                    }
                }
            }
        }
        r.close();
        return docs;
    }

    private static void emitSpeech(
            List<RawCorpusDocument> docs,
            String playFile,
            String play,
            @Nullable String spId,
            @Nullable String who,
            @Nullable Integer ftln,
            @Nullable String loc,
            @Nullable String act,
            @Nullable String scene,
            StringBuilder text,
            StringBuilder lineIndex,
            Map<String, String> cast) {
        String raw = text.toString();
        String body = raw.strip();
        if (body.isEmpty() || who == null) {
            return;
        }
        String id = firstId(who);
        String display = cast.getOrDefault(id, deriveName(id));
        Map<String, Object> meta = new HashMap<>();
        meta.put("file_path", playFile + "#" + (spId == null ? id : spId));
        meta.put("play", play);
        meta.put("character", display.toUpperCase(Locale.ROOT));
        putIfPresent(meta, "act", act);
        putIfPresent(meta, "scene", scene);
        meta.put("line_type", "dialogue");
        putIfPresent(meta, "ftln_start", ftln);
        meta.put("source", sourceUrl(play, act, scene, loc));
        meta.put("sensitivity", "low");
        meta.put("title", title(play, display, act, scene));
        // Shift each line offset left by the leading whitespace strip() removed, so offsets align
        // with the stored (and, for a single-chunk speech, chunked) body — enabling a query-time
        // lookup from a quoted phrase's offset to its exact line (line-accurate citation anchor).
        String lineIdx =
                shiftLineOffsets(lineIndex.toString(), raw.length() - raw.stripLeading().length());
        if (!lineIdx.isEmpty()) {
            meta.put("line_index", lineIdx);
        }
        docs.add(new RawCorpusDocument(body, meta));
    }

    /** Subtracts {@code lead} from each {@code off:a.s.l} entry's offset (clamped at 0). */
    private static String shiftLineOffsets(String rawIndex, int lead) {
        if (rawIndex.isEmpty() || lead == 0) {
            return rawIndex;
        }
        StringBuilder out = new StringBuilder();
        for (String pair : rawIndex.split(";")) {
            int colon = pair.indexOf(':');
            if (colon < 0) {
                continue;
            }
            int off = Math.max(0, Integer.parseInt(pair.substring(0, colon)) - lead);
            if (!out.isEmpty()) {
                out.append(';');
            }
            out.append(off).append(':').append(pair, colon + 1, pair.length());
        }
        return out.toString();
    }

    private static void emitStage(
            List<RawCorpusDocument> docs,
            String playFile,
            String play,
            @Nullable String stageId,
            @Nullable String act,
            @Nullable String scene,
            StringBuilder text) {
        String body = text.toString().strip();
        if (body.isEmpty()) {
            return;
        }
        Map<String, Object> meta = new HashMap<>();
        meta.put("file_path", playFile + "#" + (stageId == null ? "stage" : stageId));
        meta.put("play", play);
        putIfPresent(meta, "act", act);
        putIfPresent(meta, "scene", scene);
        meta.put("line_type", "stage_direction");
        meta.put("source", sourceUrl(play, act, scene, null));
        meta.put("sensitivity", "low");
        meta.put("title", play + " — stage direction" + actScene(act, scene));
        docs.add(new RawCorpusDocument(body, meta));
    }

    private static String title(
            String play, String display, @Nullable String act, @Nullable String scene) {
        return play + " — " + display + actScene(act, scene);
    }

    private static String actScene(@Nullable String act, @Nullable String scene) {
        if (act == null) {
            return "";
        }
        return scene == null ? " (" + act + ")" : " (" + act + "." + scene + ")";
    }

    /**
     * Folger Digital Texts citation URL. With a speech-head locator {@code n="act.scene.line"} it
     * deep-links to the exact line ({@code …/read/<act>/<scene>/#line-<act.scene.line>}); else
     * falls back to the scene (act + scene present) or the play landing page.
     */
    private static String sourceUrl(
            String play, @Nullable String act, @Nullable String scene, @Nullable String loc) {
        String base = FOLGER_WORKS + slug(play) + "/";
        String[] parts = loc == null ? new String[0] : loc.split("\\.");
        if (parts.length == 3) {
            return base + "read/" + parts[0] + "/" + parts[1] + "/#line-" + loc;
        }
        if (act != null && scene != null) {
            return base + "read/" + act + "/" + scene + "/";
        }
        return base;
    }

    private static String slug(String play) {
        return play.toLowerCase(Locale.ROOT).replace(" ", "-").replaceAll("[^a-z0-9-]", "");
    }

    /** {@code "#Barnardo_Ham"} (or {@code "#A #B"}) → {@code "Barnardo_Ham"}. */
    private static String firstId(String who) {
        String first = who.strip().split("\\s+")[0];
        return first.startsWith("#") ? first.substring(1) : first;
    }

    /**
     * Fallback display name when the id is not in the cast list: drop the {@code _PlayCode} suffix.
     */
    private static String deriveName(String id) {
        int us = id.lastIndexOf('_');
        return (us > 0 ? id.substring(0, us) : id).replace('_', ' ');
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

    private static @Nullable String nOf(XMLStreamReader r, String type, @Nullable String current) {
        return type.equals(attr(r, "type")) ? attr(r, "n") : current;
    }

    private static @Nullable String attr(XMLStreamReader r, String local) {
        return r.getAttributeValue(null, local);
    }

    private static @Nullable String xmlId(XMLStreamReader r) {
        return r.getAttributeValue(XML_NS, "id");
    }

    private static void putIfPresent(Map<String, Object> meta, String key, @Nullable Object value) {
        if (value != null) {
            meta.put(key, value);
        }
    }

    private static XMLStreamReader newReader(InputStream in) throws XMLStreamException {
        XMLInputFactory factory = XMLInputFactory.newInstance();
        // XXE hardening: no DTDs, no external entities (Folger files declare neither).
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return factory.createXMLStreamReader(in);
    }
}
