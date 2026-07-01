package com.devrag.ingestion;

import com.devrag.ingestion.chunk.Chunker;
import com.devrag.ingestion.kafka.ChunkProducer;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Drives the ingestion pipeline on startup (produce profile). Pulls source documents from a {@link
 * CorpusSource} (pluggable head), then chunks + dispatches. Safety hatch: when ingest.async=false
 * (default), calls ChunkProcessor directly; when ingest.async=true, publishes to Kafka for
 * ChunkConsumer to drain.
 */
@Slf4j
@Component
@Profile("produce")
public class IngestRunner implements ApplicationRunner {

    private final CorpusSource corpusSource;
    private final Chunker chunker;
    private final ChunkProcessor processor;
    private final ChunkProducer producer;
    private final IngestProperties props;
    private final ExecutorService ingestExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public IngestRunner(
            List<CorpusSource> corpusSources,
            Chunker chunker,
            ChunkProcessor processor,
            ChunkProducer producer,
            IngestProperties props) {
        // Inject ALL CorpusSource impls and pick by ingest.corpus, so a second corpus on the
        // classpath never trips single-bean autowiring. Fails fast at startup on a bad corpus id.
        this.corpusSource = CorpusSources.select(corpusSources, props.corpus());
        this.chunker = chunker;
        this.processor = processor;
        this.producer = producer;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        ingestExecutor.submit(this::ingest);
    }

    /**
     * Graceful shutdown (#3): stop abandoning the ingestion thread on app shutdown. Interrupts
     * in-flight ingestion — both the corpus load and the dispatch loop honour the interrupt — and
     * waits up to 10s so a shutdown mid-ingestion drains cleanly instead of leaking a virtual
     * thread.
     */
    @PreDestroy
    void shutdown() {
        ingestExecutor.shutdownNow();
        try {
            if (!ingestExecutor.awaitTermination(10, TimeUnit.SECONDS)) {
                log.warn("Ingestion did not stop within 10s of shutdown");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void ingest() {
        var corpusId = corpusSource.corpusId();
        log.info("Ingestion starting (corpus={}, async={})", corpusId, props.async());

        List<RawCorpusDocument> docs;
        try {
            docs = corpusSource.load();
        } catch (Exception e) {
            if (Thread.currentThread().isInterrupted()) {
                log.error("Ingestion aborted — corpus load interrupted");
            } else {
                log.error("Ingestion aborted — corpus load failed: {}", e.getMessage(), e);
            }
            return;
        }

        log.info("Processing {} docs from corpus {}", docs.size(), corpusId);

        var chunks = new AtomicInteger();
        var errors = new AtomicInteger();

        for (var doc : docs) {
            if (Thread.currentThread().isInterrupted()) {
                log.warn("Ingestion interrupted — {} chunks dispatched before stop", chunks.get());
                return;
            }
            try {
                var docChunks = chunker.chunk(doc);
                chunks.addAndGet(docChunks.size());

                if (props.async()) {
                    docChunks.forEach(producer::send);
                } else {
                    docChunks.forEach(processor::process);
                }
            } catch (Exception e) {
                errors.incrementAndGet();
                log.warn("Skipping doc {}: {}", doc.metadata().get("file_path"), e.getMessage());
            }
        }

        log.info(
                "Ingestion complete: {} docs, {} chunks dispatched, {} skipped",
                docs.size(),
                chunks.get(),
                errors.get());
    }
}
