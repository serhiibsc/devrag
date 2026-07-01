package com.devrag.ingestion.parse;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * GitHub heading-anchor slug for a {@code .adoc} rendered on github.com: lowercase, drop characters
 * that aren't word/space/hyphen, collapse whitespace to single hyphens, trim stray hyphens. E.g.
 * {@code "When to accept all origins"} → {@code when-to-accept-all-origins}. Citations append this
 * to the file URL ({@code …security-cors.adoc#when-to-accept-all-origins}) so the link lands on the
 * section the answer quoted; the Part-A text fragment then highlights the exact phrase within it.
 */
final class GithubAnchor {

    private static final Pattern NON_SLUG = Pattern.compile("[^\\w \\-]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern HYPHENS = Pattern.compile("-+");
    private static final Pattern EDGE_HYPHENS = Pattern.compile("^-+|-+$");

    private GithubAnchor() {}

    static String slug(String heading) {
        String lower = heading.toLowerCase(Locale.ROOT);
        String kept = NON_SLUG.matcher(lower).replaceAll("").strip();
        String hyphenated = WHITESPACE.matcher(kept).replaceAll("-");
        String collapsed = HYPHENS.matcher(hyphenated).replaceAll("-");
        return EDGE_HYPHENS.matcher(collapsed).replaceAll("");
    }
}
