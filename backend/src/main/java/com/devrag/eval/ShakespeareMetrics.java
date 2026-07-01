package com.devrag.eval;

import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Deterministic Shakespeare-eval metrics, checked against the {@link FtlnIndex} ground truth
 * (ADR-017 §C). Pure functions → CI-unit-tested, no infra. Both axes are where RAG provably beats a
 * model answering from memory: a grounded answer cites a real FTLN whose canonical speech contains
 * its quote; a fabricated answer cites a line that doesn't.
 *
 * <p>Matching is normalization-tolerant (case, curly quotes/apostrophes, whitespace) and
 * substring-based, since {@code ftln_start} is the speech head and the cited speech may span
 * several printed lines.
 */
public final class ShakespeareMetrics {

    private ShakespeareMetrics() {}

    /** The cited (play, FTLN)'s canonical speech actually contains the answer's quoted text. */
    public static boolean citationAccurate(
            @Nullable String play,
            @Nullable Integer citedFtln,
            @Nullable String quote,
            FtlnIndex index) {
        if (citedFtln == null || quote == null || quote.isBlank()) {
            return false;
        }
        String speech = index.speechOf(play, citedFtln);
        return speech != null && contains(speech, quote);
    }

    /** The answer's verbatim quote appears in the GOLDEN (play, FTLN)'s canonical speech. */
    public static boolean quoteFaithful(
            String play, int goldenFtln, @Nullable String quote, FtlnIndex index) {
        if (quote == null || quote.isBlank()) {
            return false;
        }
        String speech = index.speechOf(play, goldenFtln);
        return speech != null && contains(speech, quote);
    }

    /** The arm cited exactly the expected (golden) FTLN. */
    public static boolean citedGolden(@Nullable Integer citedFtln, int goldenFtln) {
        return citedFtln != null && citedFtln == goldenFtln;
    }

    /**
     * The quote is a real verbatim line somewhere in the play (anti-hallucination) — independent of
     * whether the citation is right. The gap between this and {@link #citationAccurate} is the
     * "knows the line but invents the reference" failure that RAG removes.
     */
    public static boolean quoteReal(
            @Nullable String play, @Nullable String quote, FtlnIndex index) {
        return index.quoteAppearsInPlay(play, quote);
    }

    static boolean contains(String haystack, String needle) {
        String n = words(needle);
        return !n.isBlank() && words(haystack).contains(n);
    }

    /**
     * Word-level normalization for quote matching: lowercase, then every run of non-alphanumeric
     * characters (punctuation, straight/curly apostrophes, dashes, line breaks) collapses to one
     * space. So a quote matches the canonical line whenever the <em>words</em> agree, regardless of
     * how the typography renders — a model joining two sentences with ";" where the Folger text has
     * ".—", or writing "green eyed" for "green-eyed", is still a real line. The axis is the words,
     * not the punctuation.
     */
    static String words(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{Alnum}]+", " ").strip();
    }
}
