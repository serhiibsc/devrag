package com.devrag.common.sparse;

import io.qdrant.client.QdrantClient;
import io.qdrant.client.grpc.Collections.CollectionParams;
import io.qdrant.client.grpc.Collections.CreateCollection;
import io.qdrant.client.grpc.Collections.Distance;
import io.qdrant.client.grpc.Collections.Modifier;
import io.qdrant.client.grpc.Collections.PayloadSchemaType;
import io.qdrant.client.grpc.Collections.SparseVectorConfig;
import io.qdrant.client.grpc.Collections.SparseVectorParams;
import io.qdrant.client.grpc.Collections.VectorParams;
import io.qdrant.client.grpc.Collections.VectorParamsMap;
import io.qdrant.client.grpc.Collections.VectorsConfig;
import java.util.List;
import java.util.concurrent.ExecutionException;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;

/**
 * Named-vector schema for hybrid collections ({@code devrag_<corpus>_<dim>_h}): a {@value
 * #DENSE_VECTOR} cosine vector + a {@value #SPARSE_VECTOR} sparse vector with server-side {@code
 * Modifier.Idf} (Qdrant supplies the BM25 document-frequency weighting; the client emits raw term
 * frequencies — {@link SparseVectorEncoder}). Callable from both ingestion (pre-upsert bootstrap)
 * and retrieval so the vector names never drift between write and read.
 *
 * <p>Requires Qdrant ≥ 1.10 (server-side RRF fusion + IDF modifier) — local pin is v1.18; verify
 * the managed cloud cluster before the cloud cutover.
 */
@Slf4j
@UtilityClass
public class HybridSchema {

    public static final String DENSE_VECTOR = "dense";
    public static final String SPARSE_VECTOR = "sparse";

    /**
     * Payload key holding the chunk text — pinned to Spring AI's {@code
     * QdrantVectorStore.DEFAULT_CONTENT_FIELD_NAME} (asserted by {@code PayloadCodecParityTest}) so
     * hybrid and dense collections keep an identical payload schema.
     */
    public static final String CONTENT_FIELD = "doc_content";

    /**
     * The {@code FilterSpec} axes — metadata fields the retriever may filter on. Keyword payload
     * indexes are required because managed Qdrant runs strict mode (unindexed filtering is
     * rejected). Canonical list, shared with the dense path's index bootstrap.
     */
    public static final List<String> FILTER_FIELDS =
            List.of("character", "act", "scene", "sensitivity", "play");

    /**
     * Idempotently creates the hybrid collection + filter payload indexes. If the collection
     * already exists WITHOUT the named sparse vector (typical cause: a Spring AI store created it
     * as unnamed-dense because {@code spring.ai.vectorstore.qdrant.initialize-schema} was left
     * {@code true}), this fails loudly — upserting named vectors into it would fail point-by-point
     * with a far less legible error.
     */
    public static void ensure(QdrantClient client, String collection, int dim) {
        try {
            if (Boolean.TRUE.equals(client.collectionExistsAsync(collection).get())) {
                validateExisting(client, collection);
            } else {
                client.createCollectionAsync(
                                CreateCollection.newBuilder()
                                        .setCollectionName(collection)
                                        .setVectorsConfig(
                                                VectorsConfig.newBuilder()
                                                        .setParamsMap(
                                                                VectorParamsMap.newBuilder()
                                                                        .putMap(
                                                                                DENSE_VECTOR,
                                                                                VectorParams
                                                                                        .newBuilder()
                                                                                        .setSize(
                                                                                                dim)
                                                                                        .setDistance(
                                                                                                Distance
                                                                                                        .Cosine)
                                                                                        .build())))
                                        .setSparseVectorsConfig(
                                                SparseVectorConfig.newBuilder()
                                                        .putMap(
                                                                SPARSE_VECTOR,
                                                                SparseVectorParams.newBuilder()
                                                                        .setModifier(Modifier.Idf)
                                                                        .build()))
                                        .build())
                        .get();
                log.info(
                        "Created hybrid collection {} (dense {}d cosine + sparse IDF)",
                        collection,
                        dim);
            }
            ensureFilterIndexes(client, collection);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(
                    "Interrupted ensuring hybrid collection " + collection, e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(
                    "Failed to ensure hybrid collection " + collection, e.getCause());
        }
    }

    private static void validateExisting(QdrantClient client, String collection)
            throws InterruptedException, ExecutionException {
        CollectionParams params =
                client.getCollectionInfoAsync(collection).get().getConfig().getParams();
        boolean hybrid =
                params.hasSparseVectorsConfig()
                        && params.getSparseVectorsConfig().getMapMap().containsKey(SPARSE_VECTOR)
                        && params.getVectorsConfig()
                                .getParamsMap()
                                .getMapMap()
                                .containsKey(DENSE_VECTOR);
        if (!hybrid) {
            throw new IllegalStateException(
                    "Collection '"
                            + collection
                            + "' exists but is not hybrid (missing named '"
                            + DENSE_VECTOR
                            + "'/'"
                            + SPARSE_VECTOR
                            + "' vectors). Likely created by Spring AI initialize-schema — run"
                            + " hybrid ingest with"
                            + " --spring.ai.vectorstore.qdrant.initialize-schema=false and drop"
                            + " the mis-created collection first.");
        }
        log.debug("Hybrid collection {} already exists — schema OK", collection);
    }

    /**
     * Idempotently ensures the {@link #FILTER_FIELDS} keyword payload indexes on an existing
     * collection — the single bootstrap shared by ingestion ({@link #ensure}), the dense serve path
     * ({@code CorpusVectorStores}) and the hybrid serve path ({@code QdrantRetrievalService}).
     * Managed Qdrant runs strict mode (an unindexed filter is rejected with {@code
     * INVALID_ARGUMENT: Index required …}), and a filter field ADDED to {@code FILTER_FIELDS} after
     * a collection was ingested has no index until this runs — so the serve paths call it once per
     * collection to self-heal without a re-ingest. Best-effort per field ({@code wait=true} so the
     * index exists before the query that needs it): a failure is logged, not fatal — unfiltered
     * queries still work and a genuinely missing index re-surfaces on the first filtered call.
     */
    public static void ensureFilterIndexes(QdrantClient client, String collection) {
        for (var field : FILTER_FIELDS) {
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
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException | ExecutionException e) {
                log.debug("payload index {} on {}: {}", field, collection, e.getMessage());
            }
        }
        log.info("Ensured filter payload indexes {} on {}", FILTER_FIELDS, collection);
    }
}
