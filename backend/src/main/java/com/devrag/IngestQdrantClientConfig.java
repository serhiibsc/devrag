package com.devrag;

import io.grpc.ChannelCredentials;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.TlsChannelCredentials;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Hardened Qdrant gRPC client for the bulk-ingest path only ({@code produce}/{@code consume}
 * profiles). Cloud Qdrant sits behind a load balancer that idle-kills / recycles a long-lived gRPC
 * channel; under sustained ingest write-load the channel ends up shut down and every subsequent
 * upsert fails with {@code UNAVAILABLE: Channel shutdown invoked} (the serving path never sees it —
 * one query at a time doesn't stress the channel). The default client Spring AI builds has no
 * keepalive, so the connection is torn down and not re-established. Here we build the channel
 * ourselves with keepalive pings + a long idle timeout so it stays warm through the whole run.
 *
 * <p>{@code @Profile("produce","consume")}-gated, so it only exists during ingest: Spring AI's
 * {@code @ConditionalOnMissingBean} client backs off here, and the serving / eval / deployed paths
 * keep the stock client untouched. The connection settings mirror the same {@code
 * spring.ai.vectorstore.qdrant.*} properties Spring AI reads.
 */
@Configuration
@Profile({"produce", "consume"})
class IngestQdrantClientConfig {

    @Bean
    QdrantClient qdrantClient(
            @Value("${spring.ai.vectorstore.qdrant.host:localhost}") String host,
            @Value("${spring.ai.vectorstore.qdrant.port:6334}") int port,
            @Value("${spring.ai.vectorstore.qdrant.api-key:}") String apiKey,
            @Value("${spring.ai.vectorstore.qdrant.use-tls:false}") boolean useTls) {
        ChannelCredentials credentials =
                useTls ? TlsChannelCredentials.create() : InsecureChannelCredentials.create();
        ManagedChannel channel =
                Grpc.newChannelBuilderForAddress(host, port, credentials)
                        .keepAliveTime(30, TimeUnit.SECONDS)
                        .keepAliveTimeout(10, TimeUnit.SECONDS)
                        .keepAliveWithoutCalls(true)
                        .idleTimeout(2, TimeUnit.HOURS)
                        .build();
        QdrantGrpcClient.Builder grpc =
                QdrantGrpcClient.newBuilder(channel).withTimeout(Duration.ofSeconds(60));
        if (!apiKey.isBlank()) {
            grpc = grpc.withApiKey(apiKey);
        }
        return new QdrantClient(grpc.build());
    }
}
