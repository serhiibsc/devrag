package com.devrag.ingestion.write;

import static org.assertj.core.api.Assertions.assertThat;

import com.devrag.common.sparse.HybridSchema;
import com.devrag.common.sparse.SparseVectorEncoder;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HybridUpsertWriterTest {

    private static final String CHUNK_ID = "8f14e45f-ceea-367a-9a36-dedd4bea2543";
    private static final String TEXT = "This above all: to thine own self be true";

    // Every key the drama pipeline stamps — the payload-fidelity risk is a silently dropped key.
    private static final Map<String, Object> METADATA =
            Map.ofEntries(
                    Map.entry("play", "Hamlet"),
                    Map.entry("character", "POLONIUS"),
                    Map.entry("act", "1"),
                    Map.entry("scene", "3"),
                    Map.entry("line_type", "dialogue"),
                    Map.entry("ftln_start", 562),
                    Map.entry("chunk_id", CHUNK_ID),
                    Map.entry("chunk_index", 7),
                    Map.entry("content_hash", "45c48cce-2e2d-3fbd-aa1a-fc51c7c6ad26"),
                    Map.entry("source", "https://folger.example/ham#1.3"),
                    Map.entry("section_anchor", "1.3"),
                    Map.entry("sensitivity", "low"),
                    Map.entry("line_index", "0:1.3.78"),
                    Map.entry("file_path", "Ham.xml#sp-0562"),
                    Map.entry("title", "Hamlet — Polonius (1.3)"));

    @Test
    void buildsNamedDenseAndSparseVectorsWithFullPayload() {
        float[] dense = {0.1f, 0.2f, 0.3f};
        var sparse = SparseVectorEncoder.encode(TEXT);

        var point = HybridUpsertWriter.point(CHUNK_ID, TEXT, METADATA, dense, sparse);

        assertThat(point.getId().getUuid()).isEqualTo(CHUNK_ID);

        var vectors = point.getVectors().getVectors().getVectorsMap();
        assertThat(vectors).containsOnlyKeys(HybridSchema.DENSE_VECTOR, HybridSchema.SPARSE_VECTOR);
        assertThat(vectors.get(HybridSchema.DENSE_VECTOR).getDense().getDataList())
                .containsExactly(0.1f, 0.2f, 0.3f);
        var sparseVector = vectors.get(HybridSchema.SPARSE_VECTOR).getSparse();
        assertThat(sparseVector.getIndicesList()).containsExactlyElementsOf(sparse.indices());
        assertThat(sparseVector.getValuesList()).containsExactlyElementsOf(sparse.values());

        // Payload = every metadata key + the content field, none dropped or renamed.
        var payload = point.getPayloadMap();
        assertThat(payload.keySet())
                .containsExactlyInAnyOrderElementsOf(
                        java.util.stream.Stream.concat(
                                        METADATA.keySet().stream(),
                                        java.util.stream.Stream.of(HybridSchema.CONTENT_FIELD))
                                .toList());
        assertThat(payload.get(HybridSchema.CONTENT_FIELD).getStringValue()).isEqualTo(TEXT);
        assertThat(payload.get("ftln_start").getIntegerValue()).isEqualTo(562L);
        assertThat(payload.get("content_hash").getStringValue())
                .isEqualTo("45c48cce-2e2d-3fbd-aa1a-fc51c7c6ad26");
        assertThat(payload.get("character").getStringValue()).isEqualTo("POLONIUS");
    }
}
