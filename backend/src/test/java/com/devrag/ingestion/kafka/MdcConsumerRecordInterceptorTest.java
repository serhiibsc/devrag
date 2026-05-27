package com.devrag.ingestion.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.devrag.ingestion.internal.MdcConsumerRecordInterceptor;
import java.nio.charset.StandardCharsets;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class MdcConsumerRecordInterceptorTest {

    private final MdcConsumerRecordInterceptor<String, String> interceptor =
            new MdcConsumerRecordInterceptor<>();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @SuppressWarnings("unchecked")
    @Test
    void populatesMdc_whenHeaderPresent() {
        var headers = new RecordHeaders();
        headers.add("correlationId", "req-abc".getBytes(StandardCharsets.UTF_8));
        var consumerRecord = new ConsumerRecord<>("topic", 0, 0L, "key", "value");
        consumerRecord.headers().add("correlationId", "req-abc".getBytes(StandardCharsets.UTF_8));

        interceptor.intercept(consumerRecord, mock(Consumer.class));

        assertThat(MDC.get("correlationId")).isEqualTo("req-abc");
    }

    @SuppressWarnings("unchecked")
    @Test
    void mdcUnset_whenHeaderAbsent() {
        var consumerRecord = new ConsumerRecord<>("topic", 0, 0L, "key", "value");

        interceptor.intercept(consumerRecord, mock(Consumer.class));

        assertThat(MDC.get("correlationId")).isNull();
    }

    @SuppressWarnings("unchecked")
    @Test
    void afterRecord_removesMdc() {
        MDC.put("correlationId", "to-be-removed");
        var consumerRecord = new ConsumerRecord<>("topic", 0, 0L, "key", "value");

        interceptor.afterRecord(consumerRecord, mock(Consumer.class));

        assertThat(MDC.get("correlationId")).isNull();
    }
}
