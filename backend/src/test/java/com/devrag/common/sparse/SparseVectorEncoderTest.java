package com.devrag.common.sparse;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SparseVectorEncoderTest {

    /**
     * Locks the hash function byte-for-byte (FNV-1a 32 over UTF-8, after {@code Locale.ROOT}
     * lower-casing). If any of these change, every ingested hybrid collection's sparse ids stop
     * matching query-side ids SILENTLY — a failing assertion here means "re-ingest all hybrid
     * collections", not "fix the test".
     */
    @Test
    void hashIsPinned() {
        assertThat(SparseVectorEncoder.tokenHash("frailty")).isEqualTo(-1317509698);
        assertThat(SparseVectorEncoder.tokenHash("dagger")).isEqualTo(-2143497541);
        assertThat(SparseVectorEncoder.tokenHash("thine")).isEqualTo(2059913013);
        // Non-ASCII goes through UTF-8 bytes, not chars.
        assertThat(SparseVectorEncoder.tokenHash("café")).isEqualTo(-1473556407);
    }

    @Test
    void countsTermFrequenciesCaseInsensitively() {
        var v = SparseVectorEncoder.encode("To be, or not to be");
        // to=2, be=2, or=1, not=1 — four distinct tokens.
        assertThat(v.indices()).hasSize(4);
        int toIdx = v.indices().indexOf(SparseVectorEncoder.tokenHash("to"));
        assertThat(toIdx).isNotNegative();
        assertThat(v.values().get(toIdx)).isEqualTo(2.0f);
    }

    @Test
    void splitsOnNonLetterDigitAndIgnoresEmpties() {
        var v = SparseVectorEncoder.encode("  self-slaughter! 'Tis 2b ");
        // Tokens: self, slaughter, tis, 2b — punctuation/apostrophes separate, digits stay.
        assertThat(v.indices())
                .containsExactlyInAnyOrder(
                        SparseVectorEncoder.tokenHash("self"),
                        SparseVectorEncoder.tokenHash("slaughter"),
                        SparseVectorEncoder.tokenHash("tis"),
                        SparseVectorEncoder.tokenHash("2b"));
    }

    @Test
    void indicesAreUnsignedSortedAndUnique() {
        var v = SparseVectorEncoder.encode("O that this too too sullied flesh would melt");
        for (int i = 1; i < v.indices().size(); i++) {
            assertThat(Integer.compareUnsigned(v.indices().get(i - 1), v.indices().get(i)))
                    .isNegative();
        }
    }

    @Test
    void blankTextEncodesEmpty() {
        assertThat(SparseVectorEncoder.encode("  …  ").isEmpty()).isTrue();
        assertThat(SparseVectorEncoder.encode("").isEmpty()).isTrue();
    }

    /** Ingest and query MUST agree: same text → identical vector, call after call. */
    @Test
    void encodingIsDeterministic() {
        var text = "To thine own self be true — Polonius, FTLN 0562";
        assertThat(SparseVectorEncoder.encode(text)).isEqualTo(SparseVectorEncoder.encode(text));
    }
}
