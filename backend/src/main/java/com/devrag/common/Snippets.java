package com.devrag.common;

/**
 * Shared snippet truncation so REST citations ({@code CitationHydrator}) and the MCP {@code
 * search_docs} tool emit an identical truncation tail.
 */
public final class Snippets {

    /** Unicode ellipsis (mirrors the citation lead-in) + {@code " (truncated)"}. */
    public static final String TRUNCATED_SUFFIX = "… (truncated)";

    private Snippets() {}

    /** {@code s} unchanged, or its first {@code maxChars} followed by {@link #TRUNCATED_SUFFIX}. */
    public static String truncate(String s, int maxChars) {
        return s.length() <= maxChars ? s : s.substring(0, maxChars) + TRUNCATED_SUFFIX;
    }
}
