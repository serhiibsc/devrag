package com.devrag.ingestion;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("quarkus.docs")
public record QuarkusDocsProperties(String ref, List<String> excludePrefixes) {}
