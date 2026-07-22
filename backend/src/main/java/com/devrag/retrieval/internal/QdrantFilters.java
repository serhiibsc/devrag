package com.devrag.retrieval.internal;

import com.devrag.retrieval.FilterSpec;
import io.qdrant.client.ConditionFactory;
import io.qdrant.client.grpc.Common;
import java.util.ArrayList;
import java.util.function.BiConsumer;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;

/**
 * {@link FilterSpec} → Qdrant payload filter for both retrieval legs: {@link #toExpression} feeds
 * the dense Spring-AI path, {@link #toQdrantFilter} the hybrid raw-gRPC path. Each AND-combines a
 * match-any {@code character} constraint with the exact-match scalar keys, which are walked once in
 * {@link #forEachScalar} so a new axis can't reach one leg but not the other. Empty spec → {@code
 * null} (unfiltered).
 */
final class QdrantFilters {

    private QdrantFilters() {}

    /** Dense/Spring-AI path: exact-match keys AND-combined (String EQ → {@code matchKeyword}). */
    static Filter.@Nullable Expression toExpression(FilterSpec filter) {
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
        forEachScalar(filter, (key, value) -> ops.add(fb.eq(key, value)));
        return ops.stream().reduce(fb::and).orElseThrow().build();
    }

    /**
     * Hybrid raw-gRPC path: same semantics as {@link #toExpression}, as a {@link Common.Filter}.
     */
    static Common.@Nullable Filter toQdrantFilter(FilterSpec filter) {
        if (filter.isEmpty()) {
            return null;
        }
        var builder = Common.Filter.newBuilder();
        if (!filter.characters().isEmpty()) {
            // Match-any over the speakers (see toExpression); a single-element list is exact match.
            builder.addMust(ConditionFactory.matchKeywords("character", filter.characters()));
        }
        forEachScalar(
                filter, (key, value) -> builder.addMust(ConditionFactory.matchKeyword(key, value)));
        return builder.build();
    }

    /**
     * Applies {@code sink} to each present scalar exact-match key ({@code act}, {@code scene},
     * {@code sensitivity}, {@code play}) — the one key set both emitters share.
     */
    private static void forEachScalar(FilterSpec filter, BiConsumer<String, String> sink) {
        accept(sink, "act", filter.act());
        accept(sink, "scene", filter.scene());
        accept(sink, "sensitivity", filter.sensitivity());
        accept(sink, "play", filter.play());
    }

    private static void accept(
            BiConsumer<String, String> sink, String key, @Nullable String value) {
        if (value != null) {
            sink.accept(key, value);
        }
    }
}
