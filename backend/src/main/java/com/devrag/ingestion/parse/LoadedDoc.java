package com.devrag.ingestion.parse;

/** Plain text extracted from one .adoc file, ready for chunking. */
public record LoadedDoc(String filePath, String title, String text, String sourceUrl) {}
