package com.devrag.ingestion.parse;

import com.devrag.ingestion.QuarkusDocsProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import lombok.extern.slf4j.Slf4j;
import org.asciidoctor.Asciidoctor;
import org.asciidoctor.Attributes;
import org.asciidoctor.Options;
import org.asciidoctor.SafeMode;
import org.jsoup.Jsoup;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Profile({"produce", "consume"})
public class AsciiDocLoader {

    private static final String GITHUB_BASE =
            "https://github.com/quarkusio/quarkus/blob/%s/docs/src/main/asciidoc/%s";

    private final Asciidoctor asciidoctor = Asciidoctor.Factory.create();
    private final QuarkusDocsProperties props;

    public AsciiDocLoader(QuarkusDocsProperties props) {
        this.props = props;
    }

    /**
     * Loads one .adoc file into plain text. Resolves include:: directives by setting the base
     * directory. Converts to HTML then strips tags — simplest path that handles all AsciiDoc
     * constructs without custom AST walking.
     */
    public LoadedDoc load(Path file, Path docsDir) throws IOException {
        var filename = file.getFileName().toString();
        var title = extractTitle(file);
        var sourceUrl = GITHUB_BASE.formatted(props.ref(), filename);

        var attrs =
                Attributes.builder()
                        .attribute("env-github", "")
                        .attribute("source-highlighter", "")
                        .build();
        var opts =
                Options.builder()
                        .safe(SafeMode.UNSAFE)
                        .baseDir(docsDir.toFile())
                        .attributes(attrs)
                        .toFile(false)
                        .build();

        var html = asciidoctor.convertFile(file.toFile(), opts);
        if (html == null) {
            throw new IOException("asciidoctorj returned null for " + filename);
        }

        var text = Jsoup.parse(html).text();

        log.debug("Loaded {}: {} chars", filename, text.length());
        return new LoadedDoc(docsDir.relativize(file).toString(), title, text, sourceUrl);
    }

    private String extractTitle(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8)
                .lines()
                .map(String::trim)
                .filter(l -> l.startsWith("= "))
                .findFirst()
                .map(l -> l.substring(2).trim())
                .orElse(file.getFileName().toString().replace(".adoc", ""));
    }
}
