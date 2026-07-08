package com.devrag.agent.internal.citation;

import static org.apache.commons.collections4.CollectionUtils.isEmpty;

import com.devrag.agent.RagRetrievalProperties;
import com.devrag.common.Citation;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class CitationHydrator {

    private final int snippetMaxChars;

    public CitationHydrator(RagRetrievalProperties props) {
        this.snippetMaxChars = props.snippetMaxChars();
    }

    /**
     * Hydrates citations from the LLM's 1-based indices (invariant #14). {@code answer} is the
     * answer prose used to make each citation line-precise (ADR-0009 D9.5). <b>Quarkus</b>: {@code
     * url} gains a browser text-fragment ({@code :~:text=…}) highlighting the quoted phrase.
     * <b>Drama</b>: two links — {@code url} = "Exact match" (a native {@code #line-<quoted-line>}
     * anchor, resolved from the quoted phrase's offset via the chunk's {@code line_index}) and
     * {@code contextUrl} = "Speech start" (the stored per-speech anchor) — because Folger's
     * line-highlight JS can't co-render with a text fragment in one URL.
     */
    public List<Citation> hydrate(List<Integer> indices, List<Document> documents, String answer) {
        if (isEmpty(indices)) {
            return List.of();
        }

        var seen = new LinkedHashSet<Integer>();
        for (int idx : indices) {
            // citedSourceIndices are 1-based (see prompts/rag-system.md and RagConfiguration).
            if (idx < 1 || idx > documents.size()) {
                log.warn(
                        "citedSourceIndex {} out of range (1-{}), dropping", idx, documents.size());
            } else {
                seen.add(idx);
            }
        }

        return seen.stream()
                .map(
                        idx -> {
                            var doc = documents.get(idx - 1);
                            var meta = doc.getMetadata();
                            var ftln = ftln(meta.get("ftln_start"));
                            var title =
                                    (String) meta.getOrDefault("title", "Quarkus Documentation");
                            var links =
                                    links(
                                            (String) meta.getOrDefault("source", ""),
                                            answer,
                                            doc.getText(),
                                            ftln,
                                            (String) meta.get("line_index"),
                                            chunkIndex(meta.get("chunk_index")));
                            return new Citation(
                                    idx,
                                    ftln != null ? humanizeActScene(title) : title,
                                    (String) meta.getOrDefault("file_path", ""),
                                    links.url(),
                                    links.contextUrl(),
                                    snippet(doc.getText()),
                                    doc.getScore() != null ? doc.getScore() : 0.0,
                                    ftln);
                        })
                .toList();
    }

    private record Links(String url, @Nullable String contextUrl) {}

    /**
     * Builds the "exact match" {@code url} (+ drama "speech start" {@code contextUrl}) from the
     * chunk's {@code source} anchor and the answer↔chunk phrase overlap (ADR-0009 D9.5).
     *
     * <p><b>Drama</b> ({@code ftln} present): resolve the quoted phrase's char offset (from {@link
     * TextFragment.Match}) to its exact line via the chunk's {@code line_index}, and build a native
     * {@code #line-<quoted-line>} anchor — "Exact match" — with the stored {@code #line-<head>}
     * anchor as "Speech start". The offset→line lookup only aligns on the speech's first chunk;
     * absent an index (or on a later chunk) it falls back to the single speech anchor.
     * <b>Quarkus</b>: one link carrying ONLY the text fragment — a stored {@code #section} anchor
     * is dropped when a fragment exists, because two scroll targets make the page hop (GitHub's SPA
     * re-scrolls to the anchor while the browser scrolls to the highlight). Weak-overlap citations
     * keep the stored anchor as the fallback, as do multi-line code-listing overlaps whose
     * cross-line fragment terms hop on GitHub's rendered blob.
     */
    private static Links links(
            String source,
            String answer,
            @Nullable String chunkText,
            @Nullable Integer ftln,
            @Nullable String lineIndex,
            @Nullable Integer chunkIndex) {
        if (source.isEmpty() || chunkText == null) {
            return new Links(source, null);
        }
        var m = TextFragment.match(answer, chunkText);
        if (m == null) {
            return new Links(source, null); // weak overlap → just the stored anchor
        }
        if (ftln != null) {
            // Drama: line-accurate "Exact match" (#line-<quoted-line>) + "Speech start" (the stored
            // #line-<head>). Offsets align only on the speech's first chunk.
            String quoteLoc =
                    (chunkIndex == null || chunkIndex == 0)
                            ? lineOf(lineIndex, m.chunkStart())
                            : null;
            if (quoteLoc == null) {
                return new Links(source, null); // no line index (or a later chunk) → speech anchor
            }
            var exact = stripFragment(source) + "#line-" + quoteLoc;
            // Quote on the speech's first line → exact == source → a single link.
            return exact.equals(source) ? new Links(exact, null) : new Links(exact, source);
        }
        // Quarkus: text fragment only — a stored #section anchor would compete with the fragment's
        // scroll and make the page hop; the anchor survives only on weak-overlap citations above.
        // A multi-line directive (encoded %0A) means the overlap ran into a rendered <pre> code
        // listing whose cross-line terms hop on GitHub's blob — keep the stable #section anchor.
        if (m.directive().contains("%0A")) {
            return new Links(source, null);
        }
        return new Links(stripFragment(source) + "#" + m.directive(), null);
    }

    /**
     * Floor-lookup: the locator of the last {@code off:a.s.l} entry whose offset ≤ {@code offset}.
     */
    private static @Nullable String lineOf(@Nullable String lineIndex, int offset) {
        if (lineIndex == null || lineIndex.isEmpty()) {
            return null;
        }
        String best = null;
        for (var pair : lineIndex.split(";")) {
            int colon = pair.indexOf(':');
            if (colon < 0) {
                continue;
            }
            int off;
            try {
                off = Integer.parseInt(pair.substring(0, colon));
            } catch (NumberFormatException _) {
                continue;
            }
            if (off <= offset) {
                best = pair.substring(colon + 1);
            } else {
                break; // offsets are ascending
            }
        }
        return best;
    }

    private static @Nullable Integer chunkIndex(@Nullable Object raw) {
        return raw instanceof Number n ? n.intValue() : null;
    }

    /**
     * Drops any {@code #…} fragment, e.g. {@code …/read/2/1/#line-2.1.42} → {@code …/read/2/1/}.
     */
    private static String stripFragment(String url) {
        int hash = url.indexOf('#');
        return hash >= 0 ? url.substring(0, hash) : url;
    }

    /** Drama citations carry the Folger Through Line Number; absent/non-numeric → null. */
    private static @Nullable Integer ftln(@Nullable Object raw) {
        return raw instanceof Number n ? n.intValue() : null;
    }

    private static final Pattern ACT_SCENE = Pattern.compile("\\((\\d+)\\.(\\d+)\\)$");
    private static final Pattern ACT_ONLY = Pattern.compile("\\((\\d+)\\)$");

    /**
     * Humanizes a drama title suffix: {@code "Hamlet — Polonius (1.3)"} → {@code "… (Act 1, Scene
     * 3)"}.
     */
    private static String humanizeActScene(String title) {
        var actScene = ACT_SCENE.matcher(title);
        if (actScene.find()) {
            return title.substring(0, actScene.start())
                    + "(Act "
                    + actScene.group(1)
                    + ", Scene "
                    + actScene.group(2)
                    + ")";
        }
        var actOnly = ACT_ONLY.matcher(title);
        if (actOnly.find()) {
            return title.substring(0, actOnly.start()) + "(Act " + actOnly.group(1) + ")";
        }
        return title;
    }

    private String snippet(@Nullable String text) {
        if (text == null) {
            return "";
        }
        // Drop leading whitespace + stray stage-direction punctuation (e.g. a leading ", aside")
        // so a snippet never opens on a comma; if it still begins mid-sentence, lead with an
        // ellipsis.
        var s = text.strip().replaceFirst("^[\\s\\p{Pd},;:.]+", "").strip();
        if (!s.isEmpty() && Character.isLowerCase(s.charAt(0))) {
            s = "…" + s;
        }
        return s.length() <= snippetMaxChars
                ? s
                : s.substring(0, snippetMaxChars) + "... (truncated)";
    }
}
