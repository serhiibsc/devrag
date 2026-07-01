package com.devrag.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The multi-corpus SPI selector: pick by corpusId, fail loudly (with the available ids) on a miss.
 */
class CorpusSourcesTest {

    private static CorpusSource source(String id) {
        return new CorpusSource() {
            @Override
            public String corpusId() {
                return id;
            }

            @Override
            public List<RawCorpusDocument> load() {
                return List.of();
            }
        };
    }

    @Test
    void selectsTheMatchingCorpusFromManyOnTheClasspath() {
        var quarkus = source("quarkus");
        var drama = source("drama");

        assertThat(CorpusSources.select(List.of(quarkus, drama), "drama")).isSameAs(drama);
        assertThat(CorpusSources.select(List.of(quarkus, drama), "quarkus")).isSameAs(quarkus);
    }

    @Test
    void throwsWithTheAvailableIdsWhenNoCorpusMatches() {
        assertThatThrownBy(() -> CorpusSources.select(List.of(source("quarkus")), "drama"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("drama")
                .hasMessageContaining("quarkus");
    }
}
