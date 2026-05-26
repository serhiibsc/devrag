package com.devrag.ingestion;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("ingest")
public record IngestProperties(boolean async) {}
