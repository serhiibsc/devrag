package com.devrag.ingestion.parse;

import com.devrag.ingestion.DocSection;
import java.util.List;

/**
 * Plain text extracted from one .adoc file, ready for chunking. {@code sourceUrl} is the bare
 * GitHub file URL (no fragment); {@code sections} are the AST sections with their heading-anchor
 * slugs (empty when AST parsing fell back to flat text). {@code text} is the full flattened text —
 * the join of the section texts, or the flat HTML-stripped text on the fallback path.
 */
public record LoadedDoc(
        String filePath, String title, String text, String sourceUrl, List<DocSection> sections) {}
