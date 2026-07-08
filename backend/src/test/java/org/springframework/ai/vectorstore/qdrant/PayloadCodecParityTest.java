package org.springframework.ai.vectorstore.qdrant;

import static org.assertj.core.api.Assertions.assertThat;

import com.devrag.common.sparse.HybridSchema;
import com.devrag.common.sparse.PayloadCodec;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Locks {@link PayloadCodec} to Spring AI's package-private {@code QdrantValueFactory} / {@code
 * QdrantObjectFactory} (hence this test living in their package): the hybrid raw-client path must
 * produce byte-identical payloads and read back the same Java types as the dense {@code
 * QdrantVectorStore} path, or citations/idempotence/eval scoring silently diverge between
 * collections. The metadata sample covers every key the Folger/Quarkus pipelines stamp.
 */
class PayloadCodecParityTest {

    // Representative of a real drama chunk: Strings, Integer (ftln_start, chunk_index), plus a
    // list to exercise the collection mapping.
    private static final Map<String, Object> METADATA =
            Map.ofEntries(
                    Map.entry("play", "Hamlet"),
                    Map.entry("character", "POLONIUS"),
                    Map.entry("act", "1"),
                    Map.entry("scene", "3"),
                    Map.entry("line_type", "dialogue"),
                    Map.entry("ftln_start", 562),
                    Map.entry("chunk_index", 7),
                    Map.entry("chunk_id", "8f14e45f-ceea-367a-9a36-dedd4bea2543"),
                    Map.entry("content_hash", "45c48cce-2e2d-3fbd-aa1a-fc51c7c6ad26"),
                    Map.entry(
                            "source", "https://www.folgerdigitaltexts.org/?chapter=5&play=Ham#1.3"),
                    Map.entry("section_anchor", "1.3"),
                    Map.entry("sensitivity", "low"),
                    Map.entry("line_index", "0:1.3.78;42:1.3.79"),
                    Map.entry("tags", List.of("verse", "advice")),
                    Map.entry("pi", 3.14),
                    Map.entry("flag", true));

    @Test
    void writeMatchesSpringAiValueFactory() {
        assertThat(PayloadCodec.toValueMap(METADATA))
                .isEqualTo(QdrantValueFactory.toValueMap(METADATA));
    }

    @Test
    void readMatchesSpringAiObjectFactory() {
        var payload = QdrantValueFactory.toValueMap(METADATA);
        assertThat(PayloadCodec.toObjectMap(payload))
                .isEqualTo(QdrantObjectFactory.toObjectMap(payload));
    }

    /** Full round-trip: integers come back widened to Long — identical to the dense read path. */
    @Test
    void roundTripWidensIntegersToLongLikeSpringAi() {
        var back = PayloadCodec.toObjectMap(PayloadCodec.toValueMap(METADATA));
        assertThat(back.get("ftln_start")).isEqualTo(562L);
        assertThat(back.get("play")).isEqualTo("Hamlet");
        assertThat(back.get("tags")).isEqualTo(List.of("verse", "advice"));
    }

    @Test
    void contentFieldMatchesQdrantVectorStoreDefault() {
        assertThat(HybridSchema.CONTENT_FIELD)
                .isEqualTo(QdrantVectorStore.DEFAULT_CONTENT_FIELD_NAME);
    }
}
