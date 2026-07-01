package com.devrag.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CollectionNamingTest {

    @Test
    void buildsDevragCorpusDimName() {
        assertThat(CollectionNaming.of("drama", 1536)).isEqualTo("devrag_drama_1536");
        assertThat(CollectionNaming.of("drama", 384)).isEqualTo("devrag_drama_384");
    }
}
