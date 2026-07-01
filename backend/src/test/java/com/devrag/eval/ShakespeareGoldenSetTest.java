package com.devrag.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * CI guard (no infra): every hand-labeled golden entry must resolve against the committed Folger
 * TEI — its {@code (play, goldenFtln)} exists and the speech contains {@code expectedQuote}.
 * Catches a mistyped FTLN, play name, or quote at build time, since the eval's whole premise is
 * that these are deterministically verifiable.
 */
class ShakespeareGoldenSetTest {

    @Test
    void everyGoldenEntryResolvesAndQuoteIsFaithful() {
        Path dramaDir = ShakespeareGoldenSet.locate("data/folger");
        Path yaml = ShakespeareGoldenSet.locate("docs/eval/shakespeare.yaml");

        FtlnIndex index = FtlnIndex.fromDir(dramaDir);
        List<ShakespeareEvalQuestion> questions = ShakespeareGoldenSet.load(yaml);

        assertThat(index.playCount()).isEqualTo(7);
        assertThat(questions).hasSizeGreaterThanOrEqualTo(30);

        for (ShakespeareEvalQuestion q : questions) {
            assertThat(index.speechOf(q.play(), q.goldenFtln()))
                    .as(
                            "speech for %s FTLN %d (question: %s)",
                            q.play(), q.goldenFtln(), q.question())
                    .isNotNull();
            assertThat(
                            ShakespeareMetrics.quoteFaithful(
                                    q.play(), q.goldenFtln(), q.expectedQuote(), index))
                    .as(
                            "quote \"%s\" must appear in %s FTLN %d",
                            q.expectedQuote(), q.play(), q.goldenFtln())
                    .isTrue();
        }
    }
}
