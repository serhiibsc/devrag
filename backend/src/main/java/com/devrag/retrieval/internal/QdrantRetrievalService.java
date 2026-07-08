package com.devrag.retrieval.internal;

import static com.devrag.common.Mdc.CORRELATION_ID;

import com.devrag.common.CollectionNaming;
import com.devrag.common.sparse.HybridSchema;
import com.devrag.common.sparse.PayloadCodec;
import com.devrag.common.sparse.SparseVector;
import com.devrag.common.sparse.SparseVectorEncoder;
import com.devrag.retrieval.FilterSpec;
import com.devrag.retrieval.RetrievalService;
import com.devrag.retrieval.RetrievedChunk;
import io.qdrant.client.ConditionFactory;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QueryFactory;
import io.qdrant.client.WithPayloadSelectorFactory;
import io.qdrant.client.grpc.Common;
import io.qdrant.client.grpc.Points.Fusion;
import io.qdrant.client.grpc.Points.PrefetchQuery;
import io.qdrant.client.grpc.Points.QueryPoints;
import io.qdrant.client.grpc.Points.ScoredPoint;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Slf4j
@Component
class QdrantRetrievalService implements RetrievalService {

    private final CorpusVectorStores corpusVectorStores;
    private final HybridRetrievalProperties hybridProperties;
    private final ObjectProvider<QdrantClient> qdrantClient;
    private final ObjectProvider<EmbeddingModel> embeddingModel;
    private final Map<String, String> hybridCollections = new ConcurrentHashMap<>();

    QdrantRetrievalService(
            CorpusVectorStores corpusVectorStores,
            HybridRetrievalProperties hybridProperties,
            ObjectProvider<QdrantClient> qdrantClient,
            ObjectProvider<EmbeddingModel> embeddingModel) {
        this.corpusVectorStores = corpusVectorStores;
        this.hybridProperties = hybridProperties;
        this.qdrantClient = qdrantClient;
        this.embeddingModel = embeddingModel;
    }

    @Override
    public List<RetrievedChunk> retrieve(
            String query, int topK, double minScore, String corpusId, FilterSpec filter) {
        if (hybridProperties.isHybrid(corpusId)) {
            return retrieveHybrid(query, topK, corpusId, filter);
        }
        return retrieveDense(query, topK, minScore, corpusId, filter);
    }

    private List<RetrievedChunk> retrieveDense(
            String query, int topK, double minScore, String corpusId, FilterSpec filter) {
        log.debug(
                "Retrieving chunks query='{}' topK={} minScore={} corpus={} filtered={}"
                        + " correlationId={}",
                query,
                topK,
                minScore,
                corpusId,
                !filter.isEmpty(),
                MDC.get(CORRELATION_ID));

        var builder = SearchRequest.builder().query(query).topK(topK).similarityThreshold(minScore);
        var expression = toExpression(filter);
        if (expression != null) {
            builder.filterExpression(expression);
        }

        var store = corpusVectorStores.forCorpus(corpusId);
        var docs = store.similaritySearch(builder.build());

        // Auto-relax: a filtered search that comes back empty (an over-narrow speaker filter, or a
        // follow-up that doesn't fit the pinned speaker) retries once UNFILTERED — the filter is a
        // precision aid, not a hard gate, so it never starves an answer (ADR-017 D12.3).
        if (docs.isEmpty() && !filter.isEmpty()) {
            log.debug(
                    "filtered retrieval empty (corpus={}) — relaxing to unfiltered; correlationId={}",
                    corpusId,
                    MDC.get(CORRELATION_ID));
            docs =
                    store.similaritySearch(
                            SearchRequest.builder()
                                    .query(query)
                                    .topK(topK)
                                    .similarityThreshold(minScore)
                                    .build());
        }

        var chunks =
                docs.stream()
                        .map(
                                doc ->
                                        new RetrievedChunk(
                                                doc.getId(),
                                                Objects.requireNonNullElse(doc.getText(), ""),
                                                Map.copyOf(doc.getMetadata()),
                                                doc.getScore() != null ? doc.getScore() : 0.0))
                        .toList();

        log.debug("Retrieved {} chunks correlationId={}", chunks.size(), MDC.get(CORRELATION_ID));
        return chunks;
    }

    /**
     * Hybrid path (ADR-017 D3): dense + sparse prefetch over the corpus's {@code _h} collection,
     * fused server-side with RRF in one Query API call. The {@code minScore} floor deliberately
     * does NOT apply — RRF scores are rank-based ordinals, not cosine similarities in [0,1], so a
     * cosine-calibrated threshold is meaningless here; top-K is the only cut. (That drop is the
     * direct fix for {@code search_docs} returning {@code []} on exact-quote queries.) The filter
     * applies to EACH prefetch leg, and the dense-path auto-relax semantics carry over.
     */
    private List<RetrievedChunk> retrieveHybrid(
            String query, int requestedTopK, String corpusId, FilterSpec filter) {
        var client = qdrantClient.getIfAvailable();
        var model = embeddingModel.getIfAvailable();
        if (client == null || model == null) {
            throw new IllegalStateException(
                    "Hybrid retrieval for '"
                            + corpusId
                            + "' requires QdrantClient and EmbeddingModel beans, absent in this"
                            + " context.");
        }
        // Depth floor: RRF trades head precision for tail recall (measured — hybrid@8 71% < dense
        // 79%, hybrid@12 89%), so a small requested topK is raised to min-top-k.
        int topK = hybridProperties.effectiveTopK(requestedTopK);
        var collection =
                hybridCollections.computeIfAbsent(
                        corpusId, id -> CollectionNaming.hybrid(id, model.dimensions()));
        log.debug(
                "Retrieving hybrid query='{}' topK={} (requested {}) corpus={} collection={}"
                        + " filtered={} correlationId={}",
                query,
                topK,
                requestedTopK,
                corpusId,
                collection,
                !filter.isEmpty(),
                MDC.get(CORRELATION_ID));

        var dense = toFloatList(model.embed(query));
        var sparse = SparseVectorEncoder.encode(query);
        var qdrantFilter = toQdrantFilter(filter);

        var points =
                execute(
                        client,
                        queryPoints(
                                collection,
                                dense,
                                sparse,
                                qdrantFilter,
                                topK,
                                hybridProperties.prefetchLimit()));
        if (points.isEmpty() && qdrantFilter != null) {
            log.debug(
                    "filtered hybrid retrieval empty (corpus={}) — relaxing to unfiltered;"
                            + " correlationId={}",
                    corpusId,
                    MDC.get(CORRELATION_ID));
            points =
                    execute(
                            client,
                            queryPoints(
                                    collection,
                                    dense,
                                    sparse,
                                    null,
                                    topK,
                                    hybridProperties.prefetchLimit()));
        }

        var chunks = points.stream().map(QdrantRetrievalService::toChunk).toList();
        log.debug(
                "Retrieved {} hybrid chunks correlationId={}",
                chunks.size(),
                MDC.get(CORRELATION_ID));
        return chunks;
    }

    /**
     * One hybrid query: a prefetch per vector arm (each independently filtered and capped at {@code
     * prefetchLimit}), fused by server-side RRF, top-K only — no score threshold (RRF scores aren't
     * cosine). App-side {@code RrfFuser} still fuses ACROSS multi-hop sub-queries; this fuses
     * WITHIN one call — they stack.
     */
    static QueryPoints queryPoints(
            String collection,
            List<Float> dense,
            SparseVector sparse,
            Common.@Nullable Filter filter,
            int topK,
            int prefetchLimit) {
        var densePrefetch =
                PrefetchQuery.newBuilder()
                        .setQuery(QueryFactory.nearest(dense))
                        .setUsing(HybridSchema.DENSE_VECTOR)
                        .setLimit(prefetchLimit);
        var sparsePrefetch =
                PrefetchQuery.newBuilder()
                        .setQuery(QueryFactory.nearest(sparse.values(), sparse.indices()))
                        .setUsing(HybridSchema.SPARSE_VECTOR)
                        .setLimit(prefetchLimit);
        if (filter != null) {
            densePrefetch.setFilter(filter);
            sparsePrefetch.setFilter(filter);
        }
        return QueryPoints.newBuilder()
                .setCollectionName(collection)
                .addPrefetch(densePrefetch)
                .addPrefetch(sparsePrefetch)
                .setQuery(QueryFactory.fusion(Fusion.RRF))
                .setLimit(topK)
                .setWithPayload(WithPayloadSelectorFactory.enable(true))
                .build();
    }

    /**
     * Raw Qdrant filter from the spec — same semantics as the dense path's {@link #toExpression}:
     * {@code character} matches ANY listed speaker, scalar keys are exact keyword matches, all
     * AND-combined. {@code null} when empty so the query runs unfiltered.
     */
    static Common.@Nullable Filter toQdrantFilter(FilterSpec filter) {
        if (filter.isEmpty()) {
            return null;
        }
        var builder = Common.Filter.newBuilder();
        if (!filter.characters().isEmpty()) {
            builder.addMust(ConditionFactory.matchKeywords("character", filter.characters()));
        }
        addMustEq(builder, "act", filter.act());
        addMustEq(builder, "scene", filter.scene());
        addMustEq(builder, "sensitivity", filter.sensitivity());
        return builder.build();
    }

    private static void addMustEq(
            Common.Filter.Builder builder, String key, @Nullable String value) {
        if (value != null) {
            builder.addMust(ConditionFactory.matchKeyword(key, value));
        }
    }

    /**
     * Payload → chunk, mirroring the Spring AI read: text from the content field, rest metadata.
     */
    private static RetrievedChunk toChunk(ScoredPoint point) {
        var payload = new HashMap<>(point.getPayloadMap());
        var content = payload.remove(HybridSchema.CONTENT_FIELD);
        return new RetrievedChunk(
                point.getId().getUuid(),
                content == null ? "" : content.getStringValue(),
                Map.copyOf(PayloadCodec.toObjectMap(payload)),
                point.getScore());
    }

    private static List<ScoredPoint> execute(QdrantClient client, QueryPoints query) {
        try {
            return client.queryAsync(query).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during hybrid retrieval", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(
                    "Hybrid retrieval failed (collection "
                            + query.getCollectionName()
                            + " — is the _h collection ingested?)",
                    e.getCause());
        }
    }

    private static List<Float> toFloatList(float[] embedding) {
        var list = new ArrayList<Float>(embedding.length);
        for (float component : embedding) {
            list.add(component);
        }
        return list;
    }

    /**
     * Builds a Qdrant payload filter from the spec, AND-combining each present exact-match key
     * (String EQ → Qdrant {@code matchKeyword}). Returns {@code null} when the spec is empty so the
     * search runs unfiltered.
     */
    private static Filter.@Nullable Expression toExpression(FilterSpec filter) {
        if (filter.isEmpty()) {
            return null;
        }
        var fb = new FilterExpressionBuilder();
        var ops = new ArrayList<FilterExpressionBuilder.Op>();
        if (!filter.characters().isEmpty()) {
            // Match-any over the speakers (Qdrant MatchAny) so a named-character exchange retrieves
            // every participant's lines; a single-element list behaves like an exact match.
            ops.add(fb.in("character", filter.characters().toArray()));
        }
        addEq(fb, ops, "act", filter.act());
        addEq(fb, ops, "scene", filter.scene());
        addEq(fb, ops, "sensitivity", filter.sensitivity());
        return ops.stream().reduce(fb::and).orElseThrow().build();
    }

    private static void addEq(
            FilterExpressionBuilder fb,
            List<FilterExpressionBuilder.Op> ops,
            String key,
            @Nullable String value) {
        if (value != null) {
            ops.add(fb.eq(key, value));
        }
    }
}
