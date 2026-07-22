package com.devrag.retrieval.internal;

import static java.util.stream.Collectors.toSet;
import static org.assertj.core.api.Assertions.assertThat;

import com.devrag.retrieval.FilterSpec;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.filter.Filter;

/**
 * Locks the two payload-filter emitters (dense Spring-AI {@code toExpression} + hybrid raw-gRPC
 * {@code toQdrantFilter}) and — the guard the duplication never had — that both cover the SAME key
 * set for a fully populated spec, so a new axis can't reach only one leg.
 */
class QdrantFiltersTest {

    private static final FilterSpec CHARACTER_FILTER =
            new FilterSpec(List.of("POLONIUS", "HAMLET"), "1", null, null);
    private static final FilterSpec FULL =
            new FilterSpec(List.of("HAMLET"), "3", "1", "low", "Hamlet");

    @Test
    void qdrantFilter_matchesAnyCharacterAndExactScalars() {
        var filter = QdrantFilters.toQdrantFilter(CHARACTER_FILTER);

        assertThat(filter).isNotNull();
        assertThat(filter.getMustCount()).isEqualTo(2);
        var characters = filter.getMust(0).getField();
        assertThat(characters.getKey()).isEqualTo("character");
        assertThat(characters.getMatch().getKeywords().getStringsList())
                .containsExactly("POLONIUS", "HAMLET");
        var act = filter.getMust(1).getField();
        assertThat(act.getKey()).isEqualTo("act");
        assertThat(act.getMatch().getKeyword()).isEqualTo("1");
    }

    @Test
    void qdrantFilter_matchesExactPlay() {
        var filter =
                QdrantFilters.toQdrantFilter(
                        new FilterSpec(List.of(), null, null, null, "Macbeth"));

        assertThat(filter).isNotNull();
        assertThat(filter.getMustCount()).isEqualTo(1);
        var play = filter.getMust(0).getField();
        assertThat(play.getKey()).isEqualTo("play");
        // Title-case, exact keyword — must match the ingested TEI <title> ("Macbeth", not
        // "MACBETH").
        assertThat(play.getMatch().getKeyword()).isEqualTo("Macbeth");
    }

    @Test
    void emptySpec_yieldsNullOnBothLegs() {
        assertThat(QdrantFilters.toQdrantFilter(FilterSpec.none())).isNull();
        assertThat(QdrantFilters.toExpression(FilterSpec.none())).isNull();
    }

    @Test
    void bothLegsCoverTheSameKeysForAFullSpec() {
        var qdrant = QdrantFilters.toQdrantFilter(FULL);
        assertThat(qdrant).isNotNull();
        var qdrantKeys =
                qdrant.getMustList().stream().map(c -> c.getField().getKey()).collect(toSet());
        assertThat(qdrantKeys)
                .containsExactlyInAnyOrder("character", "act", "scene", "sensitivity", "play");

        var expression = QdrantFilters.toExpression(FULL);
        assertThat(expression).isNotNull();
        assertThat(keysOf(expression)).isEqualTo(qdrantKeys);
    }

    /** Collects the constraint keys from a Spring-AI filter AST (an AND-tree of comparisons). */
    private static Set<String> keysOf(Filter.Operand op) {
        if (op instanceof Filter.Group g) {
            return keysOf(g.content());
        }
        if (op instanceof Filter.Key k) {
            return Set.of(k.key());
        }
        if (op instanceof Filter.Expression e) {
            if (e.type() == Filter.ExpressionType.AND || e.type() == Filter.ExpressionType.OR) {
                var keys = new HashSet<>(keysOf(e.left()));
                var right = e.right();
                if (right != null) {
                    keys.addAll(keysOf(right));
                }
                return keys;
            }
            return keysOf(e.left()); // comparison: the left operand is the Key
        }
        return Set.of();
    }
}
