package com.devrag.ingestion;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Ingestion knobs. {@code corpus} selects which {@link CorpusSource} a produce run ingests (by
 * {@code corpusId()}), so multiple corpora can coexist on the classpath without colliding — one run
 * ingests one corpus into its own collection (ADR-003). Defaults to {@code quarkus}.
 */
@ConfigurationProperties("ingest")
public record IngestProperties(boolean async, @DefaultValue("quarkus") String corpus) {}
