package com.devrag.ingestion.chunk;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ChunkIdTest {

    @Test
    void sameInputProducesSameId() {
        var id1 = Chunker.deterministicUuid("quarkus-config.adoc:0");
        var id2 = Chunker.deterministicUuid("quarkus-config.adoc:0");
        assertThat(id1).isEqualTo(id2);
    }

    @Test
    void differentInputsProduceDifferentIds() {
        var id0 = Chunker.deterministicUuid("quarkus-config.adoc:0");
        var id1 = Chunker.deterministicUuid("quarkus-config.adoc:1");
        var idOther = Chunker.deterministicUuid("quarkus-other.adoc:0");
        assertThat(id0).isNotEqualTo(id1).isNotEqualTo(idOther);
    }

    @Test
    void outputIsValidUuidString() {
        var id = Chunker.deterministicUuid("some-file.adoc:42");
        assertThat(id).matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }
}
