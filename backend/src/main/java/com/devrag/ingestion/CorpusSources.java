package com.devrag.ingestion;

import java.util.List;

/**
 * Selects the active {@link CorpusSource} from all impls by {@code corpusId} ({@code
 * ingest.corpus}) — injecting {@code List<CorpusSource>} lets multiple corpora coexist without a
 * {@code NoUniqueBeanDefinitionException}.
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
