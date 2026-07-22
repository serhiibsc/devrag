package com.devrag.ingestion;

import com.devrag.common.tei.TeiLine;
import com.devrag.common.tei.TeiPlayReader;
import com.devrag.common.tei.TeiSpeech;
import com.devrag.common.tei.TeiStage;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Maps a Folger play (parsed by the shared {@link TeiPlayReader}) to one {@link RawCorpusDocument}
 * per {@code <sp>} speech plus standalone {@code <stage>} direction — citation URLs, display names
 * from the cast list, and the {@code line_index} metadata string. Source-level metadata only;
 * {@code Chunker} stamps chunk ids.
 *
 * <p>{@code file_path} is {@code <playFile>#<spId>} — unique per speech, since the deterministic
 * point id is {@code file_path:chunkIndex} (a play-wide {@code file_path} would collide).
 */
final class FolgerTeiParser {

    private static final String FOLGER_WORKS = "https://www.folger.edu/explore/shakespeares-works/";

    List<RawCorpusDocument> parse(InputStream in, String playFile) {
        var read = TeiPlayReader.read(in);
        var titleOrNull = read.title();
        var play = titleOrNull != null ? titleOrNull : playFile;
        var docs = new ArrayList<RawCorpusDocument>();
        for (var node : read.nodes()) {
            @Nullable RawCorpusDocument doc =
                    switch (node) {
                        case TeiSpeech sp -> speechDoc(sp, playFile, play, read.cast());
                        case TeiStage st -> stageDoc(st, playFile, play);
                    };
            if (doc != null) {
                docs.add(doc);
            }
        }
        return docs;
    }

    private static @Nullable RawCorpusDocument speechDoc(
            TeiSpeech sp, String playFile, String play, Map<String, String> cast) {
        var who = sp.who();
        if (sp.text().isEmpty() || who == null) {
            return null;
        }
        var id = firstId(who);
        var display = cast.getOrDefault(id, deriveName(id));
        var meta = new HashMap<String, Object>();
        meta.put("file_path", playFile + "#" + (sp.id() == null ? id : sp.id()));
        meta.put("play", play);
        meta.put("character", display.toUpperCase(Locale.ROOT));
        putIfPresent(meta, "act", sp.act());
        putIfPresent(meta, "scene", sp.scene());
        meta.put("line_type", "dialogue");
        putIfPresent(meta, "ftln_start", sp.headFtln());
        meta.put("source", sourceUrl(play, sp.act(), sp.scene(), sp.headLoc()));
        meta.put("sensitivity", "low");
        meta.put("title", speechTitle(play, display, sp.act(), sp.scene()));
        var lineIndex = encodeLines(sp.lines());
        if (!lineIndex.isEmpty()) {
            meta.put("line_index", lineIndex);
        }
        return new RawCorpusDocument(sp.text(), meta);
    }

    private static @Nullable RawCorpusDocument stageDoc(TeiStage st, String playFile, String play) {
        if (st.text().isEmpty()) {
            return null;
        }
        var meta = new HashMap<String, Object>();
        meta.put("file_path", playFile + "#" + (st.id() == null ? "stage" : st.id()));
        meta.put("play", play);
        putIfPresent(meta, "act", st.act());
        putIfPresent(meta, "scene", st.scene());
        meta.put("line_type", "stage_direction");
        meta.put("source", sourceUrl(play, st.act(), st.scene(), null));
        meta.put("sensitivity", "low");
        meta.put("title", play + " — stage direction" + actScene(st.act(), st.scene()));
        return new RawCorpusDocument(st.text(), meta);
    }

    /** {@code List<TeiLine>} → the {@code "off:a.s.l;off:a.s.l;…"} {@code line_index} string. */
    private static String encodeLines(List<TeiLine> lines) {
        var out = new StringBuilder();
        for (var line : lines) {
            if (!out.isEmpty()) {
                out.append(';');
            }
            out.append(line.offset()).append(':').append(line.locator());
        }
        return out.toString();
    }

    private static String speechTitle(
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
     * Folger citation URL: a speech-head locator {@code n="act.scene.line"} deep-links to the exact
     * line; else the scene (act + scene present) or the play landing page.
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
     * Fallback display name when the id is absent from the cast list: drop the {@code _PlayCode}
     * suffix.
     */
    private static String deriveName(String id) {
        int us = id.lastIndexOf('_');
        return (us > 0 ? id.substring(0, us) : id).replace('_', ' ');
    }

    private static void putIfPresent(Map<String, Object> meta, String key, @Nullable Object value) {
        if (value != null) {
            meta.put(key, value);
        }
    }
}
