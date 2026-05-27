package com.devrag.ingestion.internal;

import com.devrag.common.Mdc;
import java.nio.charset.StandardCharsets;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.kafka.listener.RecordInterceptor;

/**
 * Reads the {@link Mdc#CORRELATION_ID} Kafka header and places it into MDC before the listener
 * runs. Removed in afterRecord so it does not leak into threads not associated with this record.
 * Missing header is tolerated — MDC stays unset rather than receiving an artificial ID.
 *
 * <p>{@code @NullMarked} so the type variables {@code K}/{@code V} carry the same non-null bounds
 * as the {@code @NullMarked} {@link RecordInterceptor} interface; the {@code intercept} return
 * stays {@code @Nullable} to honor the supertype contract (returning {@code null} drops the
 * record).
 */
@NullMarked
public class MdcConsumerRecordInterceptor<K, V> implements RecordInterceptor<K, V> {

    @Override
    public @Nullable ConsumerRecord<K, V> intercept(
            ConsumerRecord<K, V> consumerRecord, Consumer<K, V> kafkaConsumer) {
        Header header = consumerRecord.headers().lastHeader(Mdc.CORRELATION_ID);
        if (header != null) {
            MDC.put(Mdc.CORRELATION_ID, new String(header.value(), StandardCharsets.UTF_8));
        }
        return consumerRecord;
    }

    @Override
    public void afterRecord(ConsumerRecord<K, V> consumerRecord, Consumer<K, V> kafkaConsumer) {
        MDC.remove(Mdc.CORRELATION_ID);
    }
}
