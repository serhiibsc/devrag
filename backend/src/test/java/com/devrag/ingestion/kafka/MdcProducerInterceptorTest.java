package com.devrag.ingestion.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import com.devrag.ingestion.internal.MdcProducerInterceptor;
import java.nio.charset.StandardCharsets;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class MdcProducerInterceptorTest {

    private final MdcProducerInterceptor interceptor = new MdcProducerInterceptor();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void addsCorrelationIdHeader_whenMdcSet() {
        MDC.put("correlationId", "test-id-123");
        var producerRecord = new ProducerRecord<String, Object>("topic", "key", "value");

        var result = interceptor.onSend(producerRecord);

        var header = result.headers().lastHeader("correlationId");
        assertThat(header).isNotNull();
        assertThat(new String(header.value(), StandardCharsets.UTF_8)).isEqualTo("test-id-123");
    }

    @Test
    void noHeaderAdded_whenMdcEmpty() {
        var producerRecord = new ProducerRecord<String, Object>("topic", "key", "value");

        var result = interceptor.onSend(producerRecord);

        assertThat(result.headers().lastHeader("correlationId")).isNull();
    }
}
