package com.devrag.eval;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Shared Markdown-rendering helpers for the eval report writers ({@code ResultsWriter}, {@code
 * ShakespeareResultsWriter}) and the robustness eval. Table rows and the atomic file-write
 * boilerplate are identical across them; the two percentage formats deliberately differ and live
 * side by side here so the divergence is visible — the retrieval report wants one decimal and no
 * sign, the Shakespeare report a whole number with a {@code %} sign.
 */
final class MarkdownReport {

    private MarkdownReport() {}

    /** One Markdown table row: {@code | cell | cell | … |} plus a newline. */
    static String row(String... cells) {
        return "| " + String.join(" | ", cells) + " |\n";
    }

    /**
     * Creates the parent directory and writes {@code content} as UTF-8; wraps IO failure unchecked.
     */
    static void writeFile(Path out, String content) {
        try {
            var parent = out.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(out, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write " + out, e);
        }
    }

    /** A [0, 1] fraction as a one-decimal percentage, no sign (e.g. 0.889 → {@code 88.9}). */
    static String pctOneDecimal(double rate) {
        return String.format(Locale.ROOT, "%.1f", rate * 100.0);
    }

    /**
     * A [0, 1] fraction as a whole-number percentage WITH a {@code %} sign (e.g. 0.889 → {@code
     * 89%}).
     */
    static String pctWhole(double rate) {
        return String.format(Locale.ROOT, "%.0f%%", rate * 100.0);
    }
}
