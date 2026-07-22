package com.devrag.agent.internal.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.devrag.agent.CorpusKeys;
import com.devrag.agent.RagRetrievalProperties;
import com.devrag.agent.RoutingKeys;
import com.devrag.common.CorpusIds;
import com.devrag.retrieval.FilterSpec;
import com.devrag.retrieval.RetrievalService;
import com.devrag.retrieval.RetrievedChunk;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.rag.Query;

/**
 * Verifies the read-side seam: the retriever picks {@code routing.topK} / {@code routing.minScore}
 * and (ADR-017) {@code corpus.id} / {@code corpus.filter} out of {@link Query#context()} at
 * retrieve-time, each falling back to its default when the key is missing or the wrong type.
 */
@ExtendWith(MockitoExtension.class)
class VectorStoreRetrieverAdapterTest {

    private static final int DEFAULT_TOP_K = 5;
    private static final double THRESHOLD = 0.5;

    @Mock RetrievalService retrievalService;

    private VectorStoreRetrieverAdapter retriever() {
        return new VectorStoreRetrieverAdapter(
                retrievalService, new RagRetrievalProperties(DEFAULT_TOP_K, THRESHOLD, 200));
    }

    private static Query queryWithContext(Map<String, Object> context) {
        return Query.builder().text("anything").context(context).build();
    }

    private void stubRetrieve() {
        when(retrievalService.retrieve(
                        anyString(), anyInt(), anyDouble(), anyString(), any(FilterSpec.class)))
                .thenReturn(List.of());
    }

    @Test
    void readsRoutingTopKFromContext() {
        stubRetrieve();

        retriever().retrieve(queryWithContext(Map.of(RoutingKeys.CTX_TOP_K, 12)));

        verify(retrievalService)
                .retrieve("anything", 12, THRESHOLD, CorpusIds.DEFAULT, FilterSpec.none());
    }

    @Test
    void fallsBackToDefaultWhenContextKeyAbsent() {
        stubRetrieve();

        retriever().retrieve(queryWithContext(Map.of()));

        verify(retrievalService)
                .retrieve(
                        "anything", DEFAULT_TOP_K, THRESHOLD, CorpusIds.DEFAULT, FilterSpec.none());
    }

    @Test
    void fallsBackToDefaultWhenContextValueIsNotInteger() {
        stubRetrieve();

        retriever().retrieve(queryWithContext(Map.of(RoutingKeys.CTX_TOP_K, "not-an-int")));

        verify(retrievalService)
                .retrieve(
                        "anything", DEFAULT_TOP_K, THRESHOLD, CorpusIds.DEFAULT, FilterSpec.none());
    }

    @Test
    void readsRoutingMinScoreFromContext() {
        stubRetrieve();

        retriever().retrieve(queryWithContext(Map.of(RoutingKeys.CTX_MIN_SCORE, 0.8)));

        verify(retrievalService)
                .retrieve("anything", DEFAULT_TOP_K, 0.8, CorpusIds.DEFAULT, FilterSpec.none());
    }

    @Test
    void clampsOutOfRangeMinScore() {
        stubRetrieve();

        retriever().retrieve(queryWithContext(Map.of(RoutingKeys.CTX_MIN_SCORE, 1.5)));

        verify(retrievalService)
                .retrieve("anything", DEFAULT_TOP_K, 1.0, CorpusIds.DEFAULT, FilterSpec.none());
    }

    @Test
    void fallsBackToDefaultThresholdWhenMinScoreAbsent() {
        stubRetrieve();

        retriever().retrieve(queryWithContext(Map.of(RoutingKeys.CTX_TOP_K, 7)));

        verify(retrievalService)
                .retrieve("anything", 7, THRESHOLD, CorpusIds.DEFAULT, FilterSpec.none());
    }

    @Test
    void readsCorpusFromContext() {
        stubRetrieve();

        retriever().retrieve(queryWithContext(Map.of(CorpusKeys.CTX_CORPUS, CorpusIds.DRAMA)));

        verify(retrievalService)
                .retrieve("anything", DEFAULT_TOP_K, THRESHOLD, CorpusIds.DRAMA, FilterSpec.none());
    }

    @Test
    void readsFilterFromContext() {
        stubRetrieve();
        var filter = new FilterSpec(List.of("HAMLET"), null, null, null);

        retriever().retrieve(queryWithContext(Map.of(CorpusKeys.CTX_FILTER, filter)));

        verify(retrievalService)
                .retrieve("anything", DEFAULT_TOP_K, THRESHOLD, CorpusIds.DEFAULT, filter);
    }

    @Test
    void mapsChunksToDocumentsPreservingMetadataAndScore() {
        when(retrievalService.retrieve(
                        eq("anything"), anyInt(), anyDouble(), anyString(), any(FilterSpec.class)))
                .thenReturn(
                        List.of(new RetrievedChunk("id-1", "text-1", Map.of("title", "T"), 0.87)));

        var docs = retriever().retrieve(queryWithContext(Map.of()));

        assertThat(docs).hasSize(1);
        assertThat(docs.get(0).getId()).isEqualTo("id-1");
        assertThat(docs.get(0).getText()).isEqualTo("text-1");
        assertThat(docs.get(0).getMetadata()).containsEntry("title", "T");
        assertThat(docs.get(0).getScore()).isEqualTo(0.87);
    }

    @Test
    void stampsRetrievedCorpusOntoDocumentMetadata() {
        // The provenance the auto-mode "Sources" chip reads: each doc carries which corpus it came
        // from, so a fused cross-corpus result can be told apart. Original metadata is preserved.
        when(retrievalService.retrieve(
                        eq("anything"), anyInt(), anyDouble(), anyString(), any(FilterSpec.class)))
                .thenReturn(
                        List.of(new RetrievedChunk("id-1", "text-1", Map.of("title", "T"), 0.5)));

        var docs =
                retriever()
                        .retrieve(queryWithContext(Map.of(CorpusKeys.CTX_CORPUS, CorpusIds.DRAMA)));

        assertThat(docs.get(0).getMetadata())
                .containsEntry(CorpusKeys.DOC_CORPUS, CorpusIds.DRAMA)
                .containsEntry("title", "T");
    }
}
