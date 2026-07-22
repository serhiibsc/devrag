package com.devrag.ingestion.internal;

import static com.devrag.common.Mdc.CORRELATION_ID;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.util.Map;
import org.apache.kafka.clients.producer.ProducerInterceptor;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.slf4j.MDC;

/**
 * Copies the MDC correlationId into a Kafka record header so consumers can continue the trace.
 * Registered via spring.kafka.producer.properties.interceptor.classes (FQN); Kafka instantiates via
 * reflection, hence public. Header name = {@link Mdc#CORRELATION_ID} (UTF-8 bytes).
 */
public class MdcProducerInterceptor implements ProducerInterceptor<String, Object> {

    @Override
    public ProducerRecord<String, Object> onSend(ProducerRecord<String, Object> producerRecord) {
        var cid = MDC.get(CORRELATION_ID);
        if (cid != null) {
            producerRecord.headers().add(CORRELATION_ID, cid.getBytes(UTF_8));
        }
        return producerRecord;
    }

    // The header copy in onSend is the whole job; the rest of the ProducerInterceptor lifecycle
    // has nothing to do.

    @Override
    public void onAcknowledgement(RecordMetadata metadata, Exception exception) {
        // no-op
    }

    @Override
    public void close() {
        // no-op
    }

    @Override
    public void configure(Map<String, ?> configs) {
        // no-op
    }
}
