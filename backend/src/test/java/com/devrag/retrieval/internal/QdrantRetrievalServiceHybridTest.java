package com.devrag.retrieval.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.devrag.common.sparse.HybridSchema;
import com.devrag.common.sparse.SparseVectorEncoder;
import com.devrag.retrieval.FilterSpec;
import io.qdrant.client.grpc.Points.Fusion;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Locks the hybrid Query API request shape — prefetch legs, fusion, filter, and the no-floor cut.
 */
class QdrantRetrievalServiceHybridTest {

    private static final List<Float> DENSE = List.of(0.1f, 0.2f);
    private static final FilterSpec CHARACTER_FILTER =
            new FilterSpec(List.of("POLONIUS", "HAMLET"), "1", null, null);

    @Test
    void buildsDenseAndSparsePrefetchWithRrfFusionAndTopKOnly() {
        var sparse = SparseVectorEncoder.encode("to thine own self be true");

        var query =
                QdrantRetrievalService.queryPoints(
                        "devrag_drama_1024_h", DENSE, sparse, null, 8, 50);

        assertThat(query.getCollectionName()).isEqualTo("devrag_drama_1024_h");
        assertThat(query.getPrefetchCount()).isEqualTo(2);

        var densePrefetch = query.getPrefetch(0);
        assertThat(densePrefetch.getUsing()).isEqualTo(HybridSchema.DENSE_VECTOR);
        assertThat(densePrefetch.getLimit()).isEqualTo(50);
        assertThat(densePrefetch.getQuery().getNearest().getDense().getDataList())
                .containsExactlyElementsOf(DENSE);
        assertThat(densePrefetch.hasFilter()).isFalse();

        var sparsePrefetch = query.getPrefetch(1);
        assertThat(sparsePrefetch.getUsing()).isEqualTo(HybridSchema.SPARSE_VECTOR);
        assertThat(sparsePrefetch.getQuery().getNearest().getSparse().getIndicesList())
                .containsExactlyElementsOf(sparse.indices());

        assertThat(query.getQuery().getFusion()).isEqualTo(Fusion.RRF);
        assertThat(query.getLimit()).isEqualTo(8);
        assertThat(query.getWithPayload().getEnable()).isTrue();
        // RRF scores aren't cosine — no score threshold may ever be set on the fused query.
        assertThat(query.hasScoreThreshold()).isFalse();
    }

    @Test
    void appliesFilterToBothPrefetchLegs() {
        var sparse = SparseVectorEncoder.encode("frailty thy name is woman");
        var filter = QdrantRetrievalService.toQdrantFilter(CHARACTER_FILTER);

        var query =
                QdrantRetrievalService.queryPoints(
                        "devrag_drama_1024_h", DENSE, sparse, filter, 8, 50);

        assertThat(query.getPrefetch(0).getFilter()).isEqualTo(filter);
        assertThat(query.getPrefetch(1).getFilter()).isEqualTo(filter);
    }

    @Test
    void filterMatchesAnyCharacterAndExactScalars() {
        var filter = QdrantRetrievalService.toQdrantFilter(CHARACTER_FILTER);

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
    void emptyFilterSpecYieldsNullFilter() {
        assertThat(QdrantRetrievalService.toQdrantFilter(FilterSpec.none())).isNull();
    }
}
