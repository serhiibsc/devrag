package com.devrag.ingestion.parse;

import static org.assertj.core.api.Assertions.assertThat;

import com.devrag.ingestion.DocSection;
import com.devrag.ingestion.QuarkusDocsProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AsciiDocLoaderTest {

    private final AsciiDocLoader loader =
            new AsciiDocLoader(new QuarkusDocsProperties("3.36.0", List.of("_")));

    private static final String ADOC =
            """
            = CORS Reference

            Intro preamble about cross origin requests.

            == When to accept all origins

            Accept all origins only in development. Never in production.

            === Nested caution

            Be careful with credentials and cookies.

            == Configuration reference

            Set quarkus.http.cors to true.
            """;

    @Test
    void walksAstIntoAnchoredSections(@TempDir Path docsDir) throws IOException {
        Path file = docsDir.resolve("cors.adoc");
        Files.writeString(file, ADOC, StandardCharsets.UTF_8);

        LoadedDoc doc = loader.load(file, docsDir);

        // file_path / sourceUrl stay eval-safe: bare .adoc path + bare GitHub file URL (no
        // fragment).
        assertThat(doc.filePath()).isEqualTo("cors.adoc");
        assertThat(doc.title()).isEqualTo("CORS Reference");
        assertThat(doc.sourceUrl())
                .isEqualTo(
                        "https://github.com/quarkusio/quarkus/blob/3.36.0/docs/src/main/asciidoc/cors.adoc")
                .doesNotContain("#");

        // Preamble first (anchorless), then ONE DocSection per top-level (==) heading. Subsections
        // (=== Nested caution) are folded into their parent, not given their own anchor — rendering
        // at the section level avoids the AsciidoctorJ leaf-list getContent() explosion.
        assertThat(doc.sections().stream().map(DocSection::anchor))
                .containsExactly("", "when-to-accept-all-origins", "configuration-reference");

        DocSection preamble = doc.sections().get(0);
        assertThat(preamble.text()).contains("Intro preamble about cross origin requests");

        DocSection acceptAll = doc.sections().get(1);
        assertThat(acceptAll.text())
                .contains("When to accept all origins")
                .contains("Accept all origins only in development")
                // The subsection's heading + body are folded into the parent section's text.
                .contains("Nested caution")
                .contains("Be careful with credentials and cookies");

        assertThat(doc.sections().get(2).text()).contains("Set quarkus.http.cors to true");
    }
}
