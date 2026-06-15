package com.devrag.ingestion.kafka;

import com.devrag.ingestion.internal.IngestMetrics;
import com.devrag.ingestion.internal.MdcConsumerRecordInterceptor;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ContainerProperties.AckMode;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration
@Profile({"produce", "consume"})
class KafkaConfig {

    @Bean
    NewTopic chunksTopic() {
        return TopicBuilder.name(ChunkProducer.TOPIC).partitions(1).replicas(1).build();
    }

    @Bean
    NewTopic chunksDltTopic() {
        return TopicBuilder.name(ChunkProducer.TOPIC + ".dlt").partitions(1).replicas(1).build();
    }

    @Bean
    DefaultErrorHandler chunkErrorHandler(
            KafkaTemplate<String, ?> kafkaTemplate, IngestMetrics metrics) {
        // After 3 attempts (2 retries) with 2 s delay, publish to DLT
        // Default naming is {topic}-dlt (hyphen); override to use dot convention
        var recoverer =
                new DeadLetterPublishingRecoverer(
                        kafkaTemplate,
                        (r, e) -> new TopicPartition(r.topic() + ".dlt", r.partition())) {
                    // Both the 2-arg and 3-arg accept() funnel here, so this counts every DLT
                    // route.
                    @Override
                    public void accept(
                            ConsumerRecord<?, ?> rec, Consumer<?, ?> consumer, Exception ex) {
                        metrics.dltRecord();
                        super.accept(rec, consumer, ex);
                    }
                };
        return new DefaultErrorHandler(recoverer, new FixedBackOff(2_000L, 2L));
    }

    @Bean
    MdcConsumerRecordInterceptor<String, ChunkMessage> mdcConsumerRecordInterceptor() {
        return new MdcConsumerRecordInterceptor<>();
    }

    @Bean
    ConcurrentKafkaListenerContainerFactory<String, ChunkMessage> chunkListenerContainerFactory(
            ConsumerFactory<String, ChunkMessage> consumerFactory,
            DefaultErrorHandler chunkErrorHandler,
            MdcConsumerRecordInterceptor<String, ChunkMessage> mdcConsumerRecordInterceptor) {

        var factory = new ConcurrentKafkaListenerContainerFactory<String, ChunkMessage>();
        factory.setConsumerFactory(consumerFactory);
        factory.getContainerProperties().setAckMode(AckMode.MANUAL_IMMEDIATE);
        factory.setCommonErrorHandler(chunkErrorHandler);
        factory.setRecordInterceptor(mdcConsumerRecordInterceptor);
        return factory;
    }
}
