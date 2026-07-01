package com.devrag.ingestion;

import java.util.List;

/**
 * Selects the active {@link CorpusSource} from all impls on the classpath by {@code corpusId} — the
 * multi-corpus SPI seam. Injecting {@code List<CorpusSource>} (rather than a single bean) is what
 * lets a second corpus (e.g. the Folger drama loader) coexist with the Quarkus one without a {@code
 * NoUniqueBeanDefinitionException}; the {@code ingest.corpus} property picks which one a produce
 * run ingests.
 */
final class CorpusSources {

    private CorpusSources() {}

    static CorpusSource select(List<CorpusSource> sources, String corpusId) {
        return sources.stream()
                .filter(source -> source.corpusId().equals(corpusId))
                .findFirst()
                .orElseThrow(
                        () ->
                                new IllegalStateException(
                                        "No CorpusSource for ingest.corpus='"
                                                + corpusId
                                                + "'. Available: "
                                                + sources.stream()
                                                        .map(CorpusSource::corpusId)
                                                        .toList()));
    }
}
