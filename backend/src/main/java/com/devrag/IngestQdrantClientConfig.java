package com.devrag;

import io.grpc.ChannelCredentials;
import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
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
 * Hardened Qdrant gRPC client for the bulk-ingest path only ({@code produce}/{@code consume}).
 * Cloud Qdrant's load balancer idle-kills a long-lived gRPC channel; under sustained ingest
 * write-load the default (keepalive-less) client's channel shuts down and every upsert fails with
 * {@code UNAVAILABLE: Channel shutdown invoked} (serving never sees it — one query at a time
 * doesn't stress the channel). So we build the channel ourselves with keepalive pings + a long idle
 * timeout.
 *
 * <p>Profile-gated to ingest, so Spring AI's {@code @ConditionalOnMissingBean} client backs off
 * only here; serving/eval/deployed keep the stock client. Settings mirror the {@code
 * spring.ai.vectorstore.qdrant.*} properties.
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
        var channel =
                Grpc.newChannelBuilderForAddress(host, port, credentials)
                        .keepAliveTime(30, TimeUnit.SECONDS)
                        .keepAliveTimeout(10, TimeUnit.SECONDS)
                        .keepAliveWithoutCalls(true)
                        .idleTimeout(2, TimeUnit.HOURS)
                        .build();
        var grpc = QdrantGrpcClient.newBuilder(channel).withTimeout(Duration.ofSeconds(60));
        if (!apiKey.isBlank()) {
            grpc = grpc.withApiKey(apiKey);
        }
        return new QdrantClient(grpc.build());
    }
}
