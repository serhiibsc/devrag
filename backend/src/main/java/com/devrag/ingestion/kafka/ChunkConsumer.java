package com.devrag.ingestion.kafka;

import com.devrag.ingestion.ChunkProcessor;
import java.util.HashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Profile("consume")
public class ChunkConsumer {

    private final ChunkProcessor processor;

    public ChunkConsumer(ChunkProcessor processor) {
        this.processor = processor;
    }

    @KafkaListener(topics = ChunkProducer.TOPIC, containerFactory = "chunkListenerContainerFactory")
    public void consume(ChunkMessage msg, Acknowledgment ack) {
        log.debug("Received chunk id={}", msg.id());

        var doc = new Document(msg.id(), msg.text(), new HashMap<>(msg.metadata()));
        processor.process(doc);

        // ack after successful Qdrant write (invariant 12: MANUAL_IMMEDIATE)
        ack.acknowledge();
    }
}
