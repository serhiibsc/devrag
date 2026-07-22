package com.devrag.ingestion.parse;

import com.devrag.ingestion.DocSection;
import java.util.List;

/**
 * Plain text from one .adoc file, ready for chunking. {@code sections} carry heading-anchor slugs
 * (empty on the flat-text fallback); {@code text} is their join, or the HTML-stripped fallback.
 */
public record LoadedDoc(
        String filePath, String title, String text, String sourceUrl, List<DocSection> sections) {}
