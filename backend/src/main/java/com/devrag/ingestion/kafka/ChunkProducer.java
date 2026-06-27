package com.devrag.ingestion.kafka;

import com.devrag.ingestion.internal.IngestMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Profile("produce")
public class ChunkProducer {

    static final String TOPIC = "quarkus.docs.chunks";

    private final KafkaTemplate<String, ChunkMessage> kafka;
    private final IngestMetrics metrics;

    public ChunkProducer(KafkaTemplate<String, ChunkMessage> kafka, IngestMetrics metrics) {
        this.kafka = kafka;
        this.metrics = metrics;
    }

    public void send(Document doc) {
        var msg =
                new ChunkMessage(
                        doc.getId(),
                        java.util.Objects.requireNonNullElse(doc.getText(), ""),
                        doc.getMetadata());

        kafka.send(TOPIC, doc.getId(), msg)
                .whenComplete(
                        (result, ex) -> {
                            if (ex != null) {
                                log.error(
                                        "Failed to send chunk {}: {}",
                                        doc.getId(),
                                        ex.getMessage());
                            } else {
                                // Count only broker-acked publishes (acks=all + idempotence).
                                metrics.chunkPublished();
                                log.debug(
                                        "Sent chunk {} to partition {}",
                                        doc.getId(),
                                        result.getRecordMetadata().partition());
                            }
                        });
    }
}
