package com.devrag.eval;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.jspecify.annotations.Nullable;

/**
 * Ground-truth lookup from a Folger Through Line Number to that speech's canonical text, built by
 * re-parsing the committed TEI (the same {@code <sp>} → first {@code <milestone unit="ftln">} +
 * {@code <w>/<c>/<pc>} extraction the ingest parser uses). The Shakespeare eval checks each arm's
 * cited line against this index deterministically — the axis where RAG provably beats a model
 * answering from memory.
 *
 * <p><b>Keyed by (play, FTLN).</b> Each play numbers its FTLNs from 1, so an FTLN is only unique
 * <em>within</em> a play — the index nests {@code play → ftln → speech}. Standalone (no ingestion-
 * module dependency), namespace-aware StAX, no regex. Because {@code ftln_start} is the
 * <em>speech-head</em> FTLN, a lookup returns the whole speech; citation accuracy is therefore "the
 * cited speech contains the quoted span", not line-exact (matching how the corpus is chunked).
 */
public final class FtlnIndex {

    private static final String XML_NS = "http://www.w3.org/XML/1998/namespace";

    private final Map<String, Map<Integer, String>> byPlay;

    private FtlnIndex(Map<String, Map<Integer, String>> byPlay) {
        this.byPlay = byPlay;
    }

    /**
     * Builds the index from every {@code .xml} play under {@code dramaDir} (default data/folger).
     */
    public static FtlnIndex fromDir(Path dramaDir) {
        Map<String, Map<Integer, String>> all = new HashMap<>();
        try (var stream = Files.list(dramaDir)) {
            for (Path file : stream.filter(p -> p.toString().endsWith(".xml")).toList()) {
                try (InputStream in = Files.newInputStream(file)) {
                    ParsedPlay pp = parse(in);
                    all.put(norm(pp.play()), pp.speeches());
                } catch (IOException e) {
                    throw new IllegalStateException("Cannot read " + file, e);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot list drama dir " + dramaDir, e);
        }
        return new FtlnIndex(all);
    }

    /** Canonical speech text for {@code (play, ftln)}, or {@code null} when unknown. */
    public @Nullable String speechOf(@Nullable String play, int ftln) {
        if (play == null) {
            return null;
        }
        Map<Integer, String> speeches = byPlay.get(norm(play));
        return speeches == null ? null : speeches.get(ftln);
    }

    /**
     * Whether {@code quote} appears verbatim in <em>any</em> speech of {@code play} — the
     * anti-hallucination check: a real line, regardless of whether the citation points at it. A
     * model answering from memory scores high here (it knows the words) yet low on citation
     * accuracy (it invents the FTLN); RAG closes that gap. Normalization-tolerant
     * (case/curly/whitespace).
     */
    public boolean quoteAppearsInPlay(@Nullable String play, @Nullable String quote) {
        if (play == null || quote == null || quote.isBlank()) {
            return false;
        }
        Map<Integer, String> speeches = byPlay.get(norm(play));
        if (speeches == null) {
            return false;
        }
        for (String speech : speeches.values()) {
            if (ShakespeareMetrics.contains(speech, quote)) {
                return true;
            }
        }
        return false;
    }

    public int playCount() {
        return byPlay.size();
    }

    static String norm(String play) {
        return play.toLowerCase(Locale.ROOT)
                .replace('’', '\'')
                .replace('‘', '\'')
                .replaceAll("\\s+", " ")
                .strip();
    }

    /** Package-private for the unit test: wrap one play's prebuilt ftln → speech map. */
    static FtlnIndex of(String play, Map<Integer, String> speeches) {
        return new FtlnIndex(Map.of(norm(play), Map.copyOf(speeches)));
    }

    /** Package-private for the unit test: parse one TEI stream into play title + ftln → speech. */
    record ParsedPlay(String play, Map<Integer, String> speeches) {}

    static ParsedPlay parse(InputStream in) {
        try {
            return doParse(in);
        } catch (XMLStreamException e) {
            throw new IllegalStateException("FTLN index parse failed", e);
        }
    }

    private static ParsedPlay doParse(InputStream in) throws XMLStreamException {
        XMLInputFactory factory = XMLInputFactory.newInstance();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        XMLStreamReader r = factory.createXMLStreamReader(in);

        Map<Integer, String> out = new HashMap<>();
        String play = "unknown";
        boolean titleSeen = false;
        boolean inSp = false;
        boolean inSpeaker = false;
        boolean inLeaf = false;
        Integer ftln = null;
        StringBuilder text = new StringBuilder();

        while (r.hasNext()) {
            int event = r.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                switch (r.getLocalName()) {
                    case "title" -> {
                        if (!titleSeen) {
                            play = r.getElementText().strip();
                            titleSeen = true;
                        }
                    }
                    case "sp" -> {
                        inSp = true;
                        inSpeaker = false;
                        ftln = null;
                        text.setLength(0);
                    }
                    case "speaker" -> inSpeaker = true;
                    case "milestone" -> {
                        if (inSp
                                && ftln == null
                                && "ftln".equals(r.getAttributeValue(null, "unit"))) {
                            ftln = parseFtln(r.getAttributeValue(XML_NS, "id"));
                        }
                    }
                    case "w", "c", "pc" -> inLeaf = inSp && !inSpeaker;
                    default -> {
                        // structural
                    }
                }
            } else if (event == XMLStreamConstants.CHARACTERS && inLeaf) {
                text.append(r.getText());
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                switch (r.getLocalName()) {
                    case "w", "c", "pc" -> inLeaf = false;
                    case "speaker" -> inSpeaker = false;
                    case "sp" -> {
                        String body = text.toString().strip();
                        if (ftln != null && !body.isEmpty()) {
                            out.put(ftln, body);
                        }
                        inSp = false;
                    }
                    default -> {
                        // structural
                    }
                }
            }
        }
        r.close();
        return new ParsedPlay(play, out);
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
}
