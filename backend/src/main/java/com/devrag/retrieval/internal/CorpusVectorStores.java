package com.devrag.retrieval.internal;

import com.devrag.common.CollectionNaming;
import com.devrag.common.CorpusIds;
import com.devrag.common.sparse.HybridSchema;
import io.qdrant.client.QdrantClient;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Per-corpus {@link VectorStore} registry — the retrieval module owns every {@code VectorStore}, so
 * per-corpus stores are built and cached here, never in {@code agent}. {@link CorpusIds#DEFAULT}
 * (Quarkus) returns the Spring-auto-configured store unchanged — its legacy provider-tokened
 * collection name must NOT be re-derived. Every other corpus gets a {@link QdrantVectorStore} on
 * {@code CollectionNaming.of(corpusId, dim)}.
 *
 * <p>{@code QdrantClient}/{@code EmbeddingModel} resolve lazily via {@link ObjectProvider} — needed
 * only to build a non-default store, so the default path (and tests mocking the store) never
 * requires them. A manually built store isn't a Spring bean, so we call {@code
 * afterPropertiesSet()} ourselves on first build (idempotent).
 */
@Slf4j
@Component
class CorpusVectorStores {

    private final VectorStore defaultStore;
    private final ObjectProvider<QdrantClient> qdrantClient;
    private final ObjectProvider<EmbeddingModel> embeddingModel;
    private final Map<String, VectorStore> cache = new ConcurrentHashMap<>();

    CorpusVectorStores(
            VectorStore defaultStore,
            ObjectProvider<QdrantClient> qdrantClient,
            ObjectProvider<EmbeddingModel> embeddingModel) {
        this.defaultStore = defaultStore;
        this.qdrantClient = qdrantClient;
        this.embeddingModel = embeddingModel;
    }

    VectorStore forCorpus(String corpusId) {
        if (CorpusIds.DEFAULT.equals(corpusId)) {
            return defaultStore;
        }
        return cache.computeIfAbsent(corpusId, this::build);
    }

    private VectorStore build(String corpusId) {
        var client = qdrantClient.getIfAvailable();
        var model = embeddingModel.getIfAvailable();
        if (client == null || model == null) {
            throw new IllegalStateException(
                    "Per-corpus VectorStore for '"
                            + corpusId
                            + "' requires QdrantClient and EmbeddingModel beans, absent in this"
                            + " context.");
        }
        int dim = model.dimensions();
        var collection = CollectionNaming.of(corpusId, dim);
        var store =
                QdrantVectorStore.builder(client, model)
                        .collectionName(collection)
                        .initializeSchema(true)
                        .build();
        try {
            store.afterPropertiesSet();
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Failed to initialize VectorStore for corpus '"
                            + corpusId
                            + "' (collection "
                            + collection
                            + ")",
                    e);
        }
        // Strict-mode Qdrant: build the FilterSpec-axis keyword indexes once per corpus.
        HybridSchema.ensureFilterIndexes(client, collection);
        log.info(
                "Built per-corpus VectorStore corpus={} collection={} dim={}",
                corpusId,
                collection,
                dim);
        return store;
    }
}
