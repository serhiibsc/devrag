package com.devrag.ingestion;

/**
 * One AsciiDoc section: its plain text (heading + own body, excluding nested subsections, which are
 * sibling {@code DocSection}s) plus the GitHub heading-anchor slug used to deep-link a citation to
 * the section. {@code anchor} is {@code ""} for the document preamble (text before the first
 * heading) → that chunk keeps the bare file URL with no {@code #}fragment.
 */
public record DocSection(String anchor, String text) {}
