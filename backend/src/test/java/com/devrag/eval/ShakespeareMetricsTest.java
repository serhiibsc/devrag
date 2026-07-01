package com.devrag.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * The FTLN ground-truth index + the deterministic citation/quote metrics — the CI-testable spine of
 * the Shakespeare eval (no infra). A tiny TEI sample stands in for the committed plays.
 */
class ShakespeareMetricsTest {

    private static final String SAMPLE =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <TEI xmlns="http://www.tei-c.org/ns/1.0">
            <teiHeader><fileDesc><titleStmt><title>Hamlet</title></titleStmt></fileDesc></teiHeader>
            <text><body><div1 type="act" n="3"><div2 type="scene" n="1">
            <sp xml:id="sp-1" who="#Hamlet_Ham">
            <speaker><w>HAMLET</w></speaker>
            <ab>
            <milestone unit="ftln" xml:id="ftln-1710" n="3.1.64"/>
            <w>To</w><c> </c>
            <w>be</w><pc>,</pc><c> </c>
            <w>or</w><c> </c>
            <w>not</w><c> </c>
            <w>to</w><c> </c>
            <w>be</w><pc>.</pc>
            </ab>
            </sp>
            </div2></div1></body></text>
            </TEI>
            """;

    private FtlnIndex index() {
        FtlnIndex.ParsedPlay pp =
                FtlnIndex.parse(new ByteArrayInputStream(SAMPLE.getBytes(StandardCharsets.UTF_8)));
        assertThat(pp.play()).isEqualTo("Hamlet");
        assertThat(pp.speeches()).containsEntry(1710, "To be, or not to be.");
        return FtlnIndex.of(pp.play(), pp.speeches());
    }

    @Test
    void citationAccurate_whenCitedSpeechContainsTheQuote() {
        // Play name match is case-insensitive.
        assertThat(
                        ShakespeareMetrics.citationAccurate(
                                "hamlet", 1710, "to be, or not to be", index()))
                .isTrue();
        // Cited a real line but quoted something not in it → not accurate.
        assertThat(
                        ShakespeareMetrics.citationAccurate(
                                "Hamlet", 1710, "the rest is silence", index()))
                .isFalse();
        // Fabricated FTLN → not in the index → not accurate.
        assertThat(
                        ShakespeareMetrics.citationAccurate(
                                "Hamlet", 9999, "to be or not to be", index()))
                .isFalse();
        // Right FTLN but wrong play → not in that play → not accurate.
        assertThat(
                        ShakespeareMetrics.citationAccurate(
                                "Macbeth", 1710, "to be or not to be", index()))
                .isFalse();
    }

    @Test
    void quoteFaithful_normalizesCaseAndCurlyPunctuationAndWhitespace() {
        assertThat(
                        ShakespeareMetrics.quoteFaithful(
                                "Hamlet", 1710, "To  be,  or  not  to  be", index()))
                .isTrue();
        assertThat(ShakespeareMetrics.quoteFaithful("Hamlet", 1710, "fabricated line", index()))
                .isFalse();
    }

    @Test
    void citedGolden_isExactFtlnMatch() {
        assertThat(ShakespeareMetrics.citedGolden(1710, 1710)).isTrue();
        assertThat(ShakespeareMetrics.citedGolden(1711, 1710)).isFalse();
        assertThat(ShakespeareMetrics.citedGolden(null, 1710)).isFalse();
    }

    @Test
    void quoteReal_isTrueForAnyRealLineInThePlay_regardlessOfCitation() {
        // The line is real in Hamlet — true even though no FTLN is supplied (anti-hallucination).
        assertThat(ShakespeareMetrics.quoteReal("Hamlet", "to be, or not to be", index())).isTrue();
        // A fabricated line is not in the play.
        assertThat(ShakespeareMetrics.quoteReal("Hamlet", "the cat sat on the mat", index()))
                .isFalse();
        // Right line, wrong play → not in that play.
        assertThat(ShakespeareMetrics.quoteReal("Macbeth", "to be, or not to be", index()))
                .isFalse();
    }

    @Test
    void quoteMatch_isWordLevel_soPunctuationDiffersFreely() {
        // Trailing "!" the canonical line lacks.
        assertThat(ShakespeareMetrics.quoteReal("Hamlet", "to be, or not to be!", index()))
                .isTrue();
        // Different INTERNAL punctuation (";" where the Folger text has ",") — still the same
        // words.
        assertThat(ShakespeareMetrics.quoteReal("Hamlet", "To be; or not to be", index())).isTrue();
        // An all-punctuation quote must not match everything (empty-needle guard).
        assertThat(ShakespeareMetrics.quoteReal("Hamlet", "—!!!—", index())).isFalse();
    }
}
