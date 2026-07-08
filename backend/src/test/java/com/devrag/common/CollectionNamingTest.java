package com.devrag.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CollectionNamingTest {

    @Test
    void buildsDevragCorpusDimName() {
        assertThat(CollectionNaming.of("drama", 1536)).isEqualTo("devrag_drama_1536");
        assertThat(CollectionNaming.of("drama", 384)).isEqualTo("devrag_drama_384");
    }

    @Test
    void buildsHybridNameWithSuffix() {
        assertThat(CollectionNaming.hybrid("drama", 1024)).isEqualTo("devrag_drama_1024_h");
        // Hybrid naming is uniform — no legacy provider-token exception for Quarkus.
        assertThat(CollectionNaming.hybrid("quarkus", 1536)).isEqualTo("devrag_quarkus_1536_h");
    }
}
