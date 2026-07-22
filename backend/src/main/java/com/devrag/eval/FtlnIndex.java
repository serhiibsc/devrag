package com.devrag.eval;

import com.devrag.common.tei.TeiPlayReader;
import com.devrag.common.tei.TeiSpeech;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Ground-truth lookup from a Folger Through Line Number to that speech's canonical text, re-read
 * through the shared {@link TeiPlayReader} — the SAME extraction the ingest parser uses (the {@code
 * common :: tei} byte-identity contract), so each arm's cited line is scored against exactly what
 * was indexed.
 *
 * <p>Keyed by (play, FTLN): each play numbers FTLNs from 1, so an FTLN is unique only within a
 * play. {@code ftln_start} is the speech-head FTLN, so a lookup returns the whole speech — citation
 * accuracy is "the cited speech contains the quoted span", not line-exact.
 */
public final class FtlnIndex {

    private final Map<String, Map<Integer, String>> byPlay;

    private FtlnIndex(Map<String, Map<Integer, String>> byPlay) {
        this.byPlay = byPlay;
    }

    /**
     * Builds the index from every {@code .xml} play under {@code dramaDir} (default data/folger).
     */
    public static FtlnIndex fromDir(Path dramaDir) {
        var all = new HashMap<String, Map<Integer, String>>();
        try (var stream = Files.list(dramaDir)) {
            for (var file : stream.filter(p -> p.toString().endsWith(".xml")).toList()) {
                try (InputStream in = Files.newInputStream(file)) {
                    var pp = parse(in);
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
        var speeches = byPlay.get(norm(play));
        return speeches == null ? null : speeches.get(ftln);
    }

    /**
     * Whether {@code quote} appears verbatim in any speech of {@code play} — the anti-hallucination
     * check (a real line, regardless of whether the citation points at it). Normalization-tolerant.
     */
    public boolean quoteAppearsInPlay(@Nullable String play, @Nullable String quote) {
        if (play == null || quote == null || quote.isBlank()) {
            return false;
        }
        var speeches = byPlay.get(norm(play));
        if (speeches == null) {
            return false;
        }
        for (var speech : speeches.values()) {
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
        var read = TeiPlayReader.read(in);
        var speeches = new HashMap<Integer, String>();
        for (var node : read.nodes()) {
            if (node instanceof TeiSpeech sp) {
                var ftln = sp.headFtln();
                if (ftln != null && !sp.text().isEmpty()) {
                    speeches.put(ftln, sp.text());
                }
            }
        }
        var title = read.title();
        return new ParsedPlay(title != null ? title : "unknown", speeches);
    }
}
