package com.devrag.agent.internal.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.devrag.agent.RagRetrievalProperties;
import com.devrag.agent.RoutingKeys;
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
 * Verifies the Day-5 read-side seam: the retriever picks {@code routing.topK} out of {@link
 * Query#context()} (written by {@link PreRetrievalClassificationAdvisor} at write-time) and falls
 * back to the constructor default when the key is missing or not an {@link Integer}.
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

    @Test
    void readsRoutingTopKFromContext() {
        when(retrievalService.retrieve(anyString(), anyInt(), anyDouble())).thenReturn(List.of());

        retriever().retrieve(queryWithContext(Map.of(RoutingKeys.CTX_TOP_K, 12)));

        verify(retrievalService).retrieve("anything", 12, THRESHOLD);
    }

    @Test
    void fallsBackToDefaultWhenContextKeyAbsent() {
        when(retrievalService.retrieve(anyString(), anyInt(), anyDouble())).thenReturn(List.of());

        retriever().retrieve(queryWithContext(Map.of()));

        verify(retrievalService).retrieve("anything", DEFAULT_TOP_K, THRESHOLD);
    }

    @Test
    void fallsBackToDefaultWhenContextValueIsNotInteger() {
        when(retrievalService.retrieve(anyString(), anyInt(), anyDouble())).thenReturn(List.of());

        retriever().retrieve(queryWithContext(Map.of(RoutingKeys.CTX_TOP_K, "not-an-int")));

        verify(retrievalService).retrieve("anything", DEFAULT_TOP_K, THRESHOLD);
    }

    @Test
    void readsRoutingMinScoreFromContext() {
        when(retrievalService.retrieve(anyString(), anyInt(), anyDouble())).thenReturn(List.of());

        retriever().retrieve(queryWithContext(Map.of(RoutingKeys.CTX_MIN_SCORE, 0.8)));

        verify(retrievalService).retrieve("anything", DEFAULT_TOP_K, 0.8);
    }

    @Test
    void clampsOutOfRangeMinScore() {
        when(retrievalService.retrieve(anyString(), anyInt(), anyDouble())).thenReturn(List.of());

        retriever().retrieve(queryWithContext(Map.of(RoutingKeys.CTX_MIN_SCORE, 1.5)));

        verify(retrievalService).retrieve("anything", DEFAULT_TOP_K, 1.0);
    }

    @Test
    void fallsBackToDefaultThresholdWhenMinScoreAbsent() {
        when(retrievalService.retrieve(anyString(), anyInt(), anyDouble())).thenReturn(List.of());

        retriever().retrieve(queryWithContext(Map.of(RoutingKeys.CTX_TOP_K, 7)));

        verify(retrievalService).retrieve("anything", 7, THRESHOLD);
    }

    @Test
    void mapsChunksToDocumentsPreservingMetadataAndScore() {
        when(retrievalService.retrieve(eq("anything"), anyInt(), anyDouble()))
                .thenReturn(
                        List.of(new RetrievedChunk("id-1", "text-1", Map.of("title", "T"), 0.87)));

        var docs = retriever().retrieve(queryWithContext(Map.of()));

        assertThat(docs).hasSize(1);
        assertThat(docs.get(0).getId()).isEqualTo("id-1");
        assertThat(docs.get(0).getText()).isEqualTo("text-1");
        assertThat(docs.get(0).getMetadata()).containsEntry("title", "T");
        assertThat(docs.get(0).getScore()).isEqualTo(0.87);
    }
}
