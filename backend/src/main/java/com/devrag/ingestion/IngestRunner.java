package com.devrag.ingestion;

import com.devrag.ingestion.chunk.Chunker;
import com.devrag.ingestion.git.QuarkusDocsCloner;
import com.devrag.ingestion.kafka.ChunkProducer;
import com.devrag.ingestion.parse.AsciiDocLoader;
import com.devrag.ingestion.parse.CorpusFilter;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Drives the ingestion pipeline on startup (produce profile). Safety hatch: when ingest.async=false
 * (default), calls ChunkProcessor directly. When ingest.async=true, publishes to Kafka for
 * ChunkConsumer to drain.
 */
@Slf4j
@Component
@Profile("produce")
public class IngestRunner implements ApplicationRunner {

    private final QuarkusDocsCloner cloner;
    private final CorpusFilter filter;
    private final AsciiDocLoader loader;
    private final Chunker chunker;
    private final ChunkProcessor processor;
    private final ChunkProducer producer;
    private final IngestProperties props;

    public IngestRunner(
            QuarkusDocsCloner cloner,
            CorpusFilter filter,
            AsciiDocLoader loader,
            Chunker chunker,
            ChunkProcessor processor,
            ChunkProducer producer,
            IngestProperties props) {
        this.cloner = cloner;
        this.filter = filter;
        this.loader = loader;
        this.chunker = chunker;
        this.processor = processor;
        this.producer = producer;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        Thread.startVirtualThread(this::ingest);
    }

    private void ingest() {
        log.info("Ingestion starting (async={})", props.async());

        Path docsDir;
        try {
            docsDir = cloner.fetch();
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            log.error("Ingestion aborted — docs clone interrupted");
            return;
        } catch (Exception e) {
            log.error("Ingestion aborted — docs clone failed: {}", e.getMessage(), e);
            return;
        }

        List<Path> files;
        try {
            files = filter.findFiles(docsDir);
        } catch (Exception e) {
            log.error("Ingestion aborted — corpus filter failed: {}", e.getMessage(), e);
            return;
        }

        log.info("Processing {} .adoc files", files.size());

        var chunks = new AtomicInteger();
        var errors = new AtomicInteger();

        for (var file : files) {
            try {
                var loaded = loader.load(file, docsDir);
                var docChunks = chunker.chunk(loaded);
                chunks.addAndGet(docChunks.size());

                if (props.async()) {
                    docChunks.forEach(producer::send);
                } else {
                    docChunks.forEach(processor::process);
                }
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                    log.warn("Ingestion interrupted at {}, stopping", file.getFileName());
                    break;
                }
                errors.incrementAndGet();
                log.warn("Skipping {}: {}", file.getFileName(), e.getMessage());
            }
        }

        log.info(
                "Ingestion complete: {} files, {} chunks dispatched, {} skipped",
                files.size(),
                chunks.get(),
                errors.get());
    }
}
