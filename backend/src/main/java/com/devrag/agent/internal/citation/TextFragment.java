package com.devrag.agent.internal.citation;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Computes a browser <em>Text Fragment</em> directive ({@code :~:text=…}, the URL Fragment Text
 * Directive standard) that scrolls to and highlights the exact phrase an answer quoted from a cited
 * chunk. Derived entirely server-side at citation time — both the answer text and each cited
 * chunk's full text are already on hand — so it needs no model/prompt change and no re-ingest
 * (plan: precise citation deep-links).
 *
 * <p>The phrase is the <b>longest contiguous run of words present in both</b> the answer and the
 * chunk: words are compared normalized (lowercased, surrounding punctuation stripped, inline {@code
 * [n]} citation markers removed), but the emitted directive uses the chunk's <em>verbatim</em> text
 * for that run so it matches the rendered page exactly. Below a small threshold (too few words /
 * chars) it returns {@code null} so trivial or ambiguous overlaps don't highlight — the citation
 * then keeps its plain line/file anchor. Long runs are encoded as {@code text=<start>,<end>}
 * (first/last few words only) to keep the URL short while still highlighting the whole span;
 * unsupported browsers ignore the directive and land on the element anchor.
 */
final class TextFragment {

    /** Below these the overlap is too weak to be a confident, unambiguous highlight. */
    private static final int MIN_WORDS = 4;

    private static final int MIN_CHARS = 15;

    /**
     * Runs longer than this are encoded as {@code start,end} rather than one long {@code text=}.
     */
    private static final int INLINE_MAX_WORDS = 9;

    /** Words taken from each end when encoding a long run as a {@code start,end} pair. */
    private static final int BOUND_WORDS = 4;

    /**
     * Inline {@code [1]} / {@code [1, 2]} citation markers the answer carries but the chunk does
     * not.
     */
    private static final Pattern CITATION_MARKER = Pattern.compile("\\[\\s*\\d[\\d\\s,]*]");

    private TextFragment() {}

    /**
     * The text-fragment directive ({@code :~:text=…}) for the longest verbatim run shared between
     * {@code answer} and {@code chunkText}, or {@code null} when the overlap is below threshold.
     * The caller appends it to the citation URL (after {@code #} or an existing element anchor).
     */
    // A matched phrase: the text-fragment directive + the chunk char offset it begins at.
    record Match(String directive, int chunkStart) {}

    /**
     * The longest shared run between {@code answer} and {@code chunkText} as a {@link Match} — the
     * {@code directive} plus {@code chunkStart} (used to resolve a drama quote to its exact line,
     * ADR-0009 D9.5); {@code null} when the overlap is below threshold.
     */
    static @Nullable Match match(String answer, String chunkText) {
        List<String> answerWords = normalizedWords(stripMarkers(answer));
        List<Token> chunkTokens = tokenize(chunkText);
        if (answerWords.isEmpty() || chunkTokens.isEmpty()) {
            return null;
        }

        Run run = longestCommonRun(answerWords, chunkTokens);
        if (run == null || run.length() < MIN_WORDS) {
            return null;
        }

        int chunkStart = run.startOffset(chunkTokens);
        String phrase = chunkText.substring(chunkStart, run.endOffset(chunkTokens));
        if (phrase.strip().length() < MIN_CHARS) {
            return null;
        }

        if (run.length() <= INLINE_MAX_WORDS) {
            return new Match(":~:text=" + encode(phrase), chunkStart);
        }
        // Long run: highlight start..end by naming only the first/last few words (shorter, robust
        // URL).
        int headEnd = run.start + BOUND_WORDS - 1;
        int tailStart = run.end() - BOUND_WORDS + 1;
        String head =
                chunkText.substring(
                        chunkTokens.get(run.start).start(), chunkTokens.get(headEnd).end());
        String tail =
                chunkText.substring(
                        chunkTokens.get(tailStart).start(), chunkTokens.get(run.end()).end());
        return new Match(":~:text=" + encode(head) + "," + encode(tail), chunkStart);
    }

    /** The directive alone (Quarkus path, which has no per-line index). */
    static @Nullable String directive(String answer, String chunkText) {
        Match m = match(answer, chunkText);
        return m == null ? null : m.directive();
    }

    /** Longest run of equal normalized words, ending positions tracked on the chunk side. */
    private static @Nullable Run longestCommonRun(List<String> answer, List<Token> chunk) {
        int n = answer.size();
        int m = chunk.size();
        int[] prev = new int[m + 1];
        int[] curr = new int[m + 1];
        int bestLen = 0;
        int bestChunkEnd = -1;
        for (int i = 1; i <= n; i++) {
            for (int j = 1; j <= m; j++) {
                if (answer.get(i - 1).equals(chunk.get(j - 1).norm())) {
                    curr[j] = prev[j - 1] + 1;
                    if (curr[j] > bestLen) {
                        bestLen = curr[j];
                        bestChunkEnd = j - 1;
                    }
                } else {
                    curr[j] = 0;
                }
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
            java.util.Arrays.fill(curr, 0);
        }
        return bestLen == 0 ? null : new Run(bestChunkEnd - bestLen + 1, bestLen);
    }

    /**
     * A whitespace-delimited chunk token: verbatim offsets + the normalized form used for matching.
     */
    private record Token(int start, int end, String norm) {}

    /** A matched run of {@code length} chunk words starting at chunk-token index {@code start}. */
    private record Run(int start, int length) {
        int end() {
            return start + length - 1;
        }

        int startOffset(List<Token> tokens) {
            return tokens.get(start).start();
        }

        int endOffset(List<Token> tokens) {
            return tokens.get(end()).end();
        }
    }

    private static List<Token> tokenize(String text) {
        var tokens = new ArrayList<Token>();
        Matcher m = Pattern.compile("\\S+").matcher(text);
        while (m.find()) {
            String norm = norm(m.group());
            if (!norm.isEmpty()) {
                tokens.add(new Token(m.start(), m.end(), norm));
            }
        }
        return tokens;
    }

    private static List<String> normalizedWords(String text) {
        var words = new ArrayList<String>();
        for (String raw : text.split("\\s+")) {
            String norm = norm(raw);
            if (!norm.isEmpty()) {
                words.add(norm);
            }
        }
        return words;
    }

    private static String stripMarkers(String text) {
        return CITATION_MARKER.matcher(text).replaceAll(" ");
    }

    /**
     * Lowercase and strip surrounding non-alphanumerics; interior punctuation (apostrophes,
     * hyphens) kept.
     */
    private static String norm(String token) {
        String lower = token.toLowerCase(Locale.ROOT);
        int s = 0;
        int e = lower.length();
        while (s < e && !Character.isLetterOrDigit(lower.charAt(s))) {
            s++;
        }
        while (e > s && !Character.isLetterOrDigit(lower.charAt(e - 1))) {
            e--;
        }
        return lower.substring(s, e);
    }

    /**
     * Percent-encode a directive term. {@link URLEncoder} already encodes the term separator {@code
     * ,} (→ {@code %2C}) and directive separator {@code &} (→ {@code %26}); we additionally force
     * {@code %20} for spaces (not {@code +}) and encode {@code -} so a leading/trailing hyphen
     * can't be misread as the text directive's prefix/suffix delimiter.
     */
    private static String encode(String text) {
        return URLEncoder.encode(text.strip(), StandardCharsets.UTF_8)
                .replace("+", "%20")
                .replace("-", "%2D");
    }
}
