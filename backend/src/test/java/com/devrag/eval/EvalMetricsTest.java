package com.devrag.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class EvalMetricsTest {

    private static final double EPS = 1e-9;

    @Test
    void recall_singleGoldenInTopK_isOne() {
        assertThat(
                        EvalMetrics.recallAtK(
                                List.of("a.adoc", "b.adoc", "c.adoc"), Set.of("b.adoc"), 3))
                .isEqualTo(1.0);
    }

    @Test
    void recall_noHit_isZero() {
        assertThat(EvalMetrics.recallAtK(List.of("x.adoc", "y.adoc"), Set.of("b.adoc"), 5))
                .isZero();
    }

    @Test
    void recall_multiGoldenPartiallyHit_isFraction() {
        // golden {a, b}; only a in the top-k → 1/2.
        assertThat(
                        EvalMetrics.recallAtK(
                                List.of("a.adoc", "x.adoc"), Set.of("a.adoc", "b.adoc"), 2))
                .isEqualTo(0.5);
    }

    @Test
    void recall_dedupesBeforeTakingK() {
        // [a, a, b] with k=2 → distinct {a, b}; duplicate 'a' does not consume a slot, so 'b' still
        // counts → 1.0 (a naive non-deduped take-2 would stop at [a, a] and miss it).
        assertThat(
                        EvalMetrics.recallAtK(
                                List.of("a.adoc", "a.adoc", "b.adoc"), Set.of("b.adoc"), 2))
                .isEqualTo(1.0);
    }

    @Test
    void recall_kTruncatesDistinctFiles() {
        // golden 'c' sits at the 3rd distinct file; k=2 excludes it → 0.0.
        assertThat(
                        EvalMetrics.recallAtK(
                                List.of("a.adoc", "b.adoc", "c.adoc"), Set.of("c.adoc"), 2))
                .isZero();
    }

    @Test
    void rr_firstChunkGolden_isOne() {
        assertThat(EvalMetrics.reciprocalRank(List.of("b.adoc", "x.adoc"), Set.of("b.adoc")))
                .isEqualTo(1.0);
    }

    @Test
    void rr_goldenAtSecondPosition_isHalf() {
        assertThat(EvalMetrics.reciprocalRank(List.of("x.adoc", "b.adoc"), Set.of("b.adoc")))
                .isEqualTo(0.5);
    }

    @Test
    void rr_usesChunkOrderNotFileDedupe() {
        // [x, x, g]: first golden hit is at chunk position 3 → 1/3. File-deduping first would
        // collapse to [x, g] and wrongly give 1/2 — this pins the chunk-order semantics.
        assertThat(
                        EvalMetrics.reciprocalRank(
                                List.of("x.adoc", "x.adoc", "g.adoc"), Set.of("g.adoc")))
                .isCloseTo(1.0 / 3, within(EPS));
    }

    @Test
    void rr_noHit_isZero() {
        assertThat(EvalMetrics.reciprocalRank(List.of("x.adoc", "y.adoc"), Set.of("b.adoc")))
                .isZero();
    }
}
