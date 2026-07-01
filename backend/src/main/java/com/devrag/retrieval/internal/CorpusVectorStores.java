package com.devrag.retrieval.internal;

import com.devrag.common.CollectionNaming;
import com.devrag.common.CorpusIds;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.grpc.Collections.PayloadSchemaType;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Per-corpus {@link VectorStore} registry — the query-path realization of collection-per-corpus
 * (ADR-003 / ADR-017). The retrieval module owns every {@code VectorStore} reference (invariant
 * 15), so the per-corpus stores are built and cached here, never in {@code agent}.
 *
 * <p>{@link CorpusIds#DEFAULT} (Quarkus) returns the Spring-auto-configured store unchanged — its
 * legacy collection name is provider-tokened, not {@code devrag_<corpus>_<dim>}, so it must NOT be
 * re-derived (keeps the measurement corpus byte-for-byte). Every other corpus gets a {@link
 * QdrantVectorStore} on {@code CollectionNaming.of(corpusId, dim)} over the same Qdrant client +
 * embedding model.
 *
 * <p>The {@code QdrantClient} / {@code EmbeddingModel} are resolved lazily via {@link
 * ObjectProvider}: they are needed only to <em>build a non-default corpus store</em>, so the
 * default-corpus path (and the many test contexts that mock the {@code VectorStore} without an
 * embedding bean) never requires them. A manually built {@code QdrantVectorStore} is not a Spring
 * bean, so Spring never calls its {@code afterPropertiesSet()} (where collection creation lives);
 * we call it here on first build (idempotent — guarded by {@code isCollectionExists}).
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
        QdrantClient client = qdrantClient.getIfAvailable();
        EmbeddingModel model = embeddingModel.getIfAvailable();
        if (client == null || model == null) {
            throw new IllegalStateException(
                    "Per-corpus VectorStore for '"
                            + corpusId
                            + "' requires QdrantClient and EmbeddingModel beans, absent in this"
                            + " context.");
        }
        int dim = model.dimensions();
        String collection = CollectionNaming.of(corpusId, dim);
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
        ensureFilterIndexes(client, collection);
        log.info(
                "Built per-corpus VectorStore corpus={} collection={} dim={}",
                corpusId,
                collection,
                dim);
        return store;
    }

    /** The {@code FilterSpec} axes — the metadata fields the retriever may filter on. */
    private static final List<String> FILTER_FIELDS =
            List.of("character", "act", "scene", "sensitivity");

    /**
     * Create a keyword payload index for each {@code FilterSpec} field. {@code initializeSchema}
     * creates the collection but not metadata indexes, and managed Qdrant runs in strict mode
     * (unindexed filtering is rejected with {@code INVALID_ARGUMENT: Index required …}). Idempotent
     * and run once per corpus (the store is cached), with {@code wait=true} so the index exists
     * before the first filtered query. Best-effort per field: a failure is logged, not fatal — an
     * unfiltered query still works, and a genuinely missing index re-surfaces on the filtered call.
     */
    private void ensureFilterIndexes(QdrantClient client, String collection) {
        for (String field : FILTER_FIELDS) {
            try {
                client.createPayloadIndexAsync(
                                collection,
                                field,
                                PayloadSchemaType.Keyword,
                                null,
                                true,
                                null,
                                null)
                        .get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted creating payload index " + field, e);
            } catch (RuntimeException | java.util.concurrent.ExecutionException e) {
                log.debug("payload index {} on {}: {}", field, collection, e.getMessage());
            }
        }
        log.info("Ensured filter payload indexes {} on {}", FILTER_FIELDS, collection);
    }
}
