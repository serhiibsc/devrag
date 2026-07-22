package com.devrag.ingestion.internal;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Ingestion-stage counters — one low-cardinality counter per pipeline stage (no per-chunk tags).
 * The sync and async triggers share the {@link com.devrag.ingestion.ChunkProcessor} chain, so
 * embed/write counts aren't doubled. Names follow {@code devrag.<area>.<stage>} → {@code
 * devrag_ingest_*_total}.
 */
@Component
@Profile({"produce", "consume"})
public class IngestMetrics {

    private final Counter chunksParsed;
    private final Counter chunksPublished;
    private final Counter chunksEmbedded;
    private final Counter embedApiCalls;
    private final Counter qdrantWrites;
    private final Counter dltCount;

    public IngestMetrics(MeterRegistry registry) {
        this.chunksParsed =
                Counter.builder("devrag.ingest.chunks.parsed")
                        .description("Chunks emitted by the splitter")
                        .register(registry);
        this.chunksPublished =
                Counter.builder("devrag.ingest.chunks.published")
                        .description("Chunks published to the Kafka topic")
                        .register(registry);
        this.chunksEmbedded =
                Counter.builder("devrag.ingest.chunks.embedded")
                        .description("Chunks that completed embed + write")
                        .register(registry);
        this.embedApiCalls =
                Counter.builder("devrag.ingest.embed.api.calls")
                        .description("Embedding-model calls via VectorStore.add (counts retries)")
                        .register(registry);
        this.qdrantWrites =
                Counter.builder("devrag.ingest.qdrant.writes")
                        .description("Successful VectorStore.add writes to Qdrant")
                        .register(registry);
        this.dltCount =
                Counter.builder("devrag.ingest.dlt.count")
                        .description("Records routed to the dead-letter topic")
                        .register(registry);
    }

    public void chunksParsed(int count) {
        chunksParsed.increment(count);
    }

    public void chunkPublished() {
        chunksPublished.increment();
    }

    public void chunkEmbedded() {
        chunksEmbedded.increment();
    }

    public void embedApiCall() {
        embedApiCalls.increment();
    }

    public void qdrantWrite() {
        qdrantWrites.increment();
    }

    public void dltRecord() {
        dltCount.increment();
    }
}
