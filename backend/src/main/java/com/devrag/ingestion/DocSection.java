package com.devrag.ingestion;

/**
 * One AsciiDoc section: plain text (heading + own body; nested subsections are sibling {@code
 * DocSection}s) plus its GitHub heading-anchor slug. {@code anchor} is {@code ""} for the preamble
 * (before the first heading) → that chunk keeps the bare file URL.
 */
public record DocSection(String anchor, String text) {}
