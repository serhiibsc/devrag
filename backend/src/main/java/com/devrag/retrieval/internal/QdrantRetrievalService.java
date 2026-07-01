package com.devrag.retrieval.internal;

import static com.devrag.common.Mdc.CORRELATION_ID;

import com.devrag.retrieval.FilterSpec;
import com.devrag.retrieval.RetrievalService;
import com.devrag.retrieval.RetrievedChunk;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.stereotype.Component;

@Slf4j
@Component
class QdrantRetrievalService implements RetrievalService {

    private final CorpusVectorStores corpusVectorStores;

    QdrantRetrievalService(CorpusVectorStores corpusVectorStores) {
        this.corpusVectorStores = corpusVectorStores;
    }

    @Override
    public List<RetrievedChunk> retrieve(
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
        Filter.@Nullable Expression expression = toExpression(filter);
        if (expression != null) {
            builder.filterExpression(expression);
        }

        var docs = corpusVectorStores.forCorpus(corpusId).similaritySearch(builder.build());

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
     * Builds a Qdrant payload filter from the spec, AND-combining each present exact-match key
     * (String EQ → Qdrant {@code matchKeyword}). Returns {@code null} when the spec is empty so the
     * search runs unfiltered.
     */
    private static Filter.@Nullable Expression toExpression(FilterSpec filter) {
        if (filter.isEmpty()) {
            return null;
        }
        var fb = new FilterExpressionBuilder();
        List<FilterExpressionBuilder.Op> ops = new ArrayList<>();
        addEq(fb, ops, "character", filter.character());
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
