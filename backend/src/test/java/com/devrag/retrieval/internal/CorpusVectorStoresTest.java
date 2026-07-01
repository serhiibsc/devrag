package com.devrag.retrieval.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;

import com.devrag.common.CorpusIds;
import io.qdrant.client.QdrantClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;

/**
 * The default-corpus branch is the only part of the registry assertable without live Qdrant: it
 * must return the auto-configured store untouched (keeps the Quarkus measurement collection
 * byte-for-byte) and never reach for the Qdrant client / embedding model providers to rebuild it.
 */
@ExtendWith(MockitoExtension.class)
class CorpusVectorStoresTest {

    @Mock VectorStore defaultStore;
    @Mock ObjectProvider<QdrantClient> qdrantClient;
    @Mock ObjectProvider<EmbeddingModel> embeddingModel;

    @Test
    void defaultCorpusReturnsAutoConfiguredStoreWithoutBuilding() {
        var registry = new CorpusVectorStores(defaultStore, qdrantClient, embeddingModel);

        VectorStore result = registry.forCorpus(CorpusIds.DEFAULT);

        assertThat(result).isSameAs(defaultStore);
        verifyNoInteractions(qdrantClient, embeddingModel);
    }
}
