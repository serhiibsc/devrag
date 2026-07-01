package com.devrag.ingestion.parse;

import com.devrag.ingestion.DocSection;
import com.devrag.ingestion.QuarkusDocsProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.asciidoctor.Asciidoctor;
import org.asciidoctor.Attributes;
import org.asciidoctor.Options;
import org.asciidoctor.SafeMode;
import org.asciidoctor.ast.Document;
import org.asciidoctor.ast.Section;
import org.asciidoctor.ast.StructuralNode;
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
     * Loads one .adoc file into per-section plain text. Resolves {@code include::} directives via
     * the base directory and UNSAFE mode, then walks the asciidoctorj AST so each {@link
     * DocSection} carries a GitHub heading-anchor slug — letting a citation deep-link to the
     * section (Part B). If the AST walk yields nothing (parse trouble), falls back to the prior
     * convert→HTML→strip path with no sections, so a file is never dropped for lack of structure.
     */
    public LoadedDoc load(Path file, Path docsDir) throws IOException {
        var filename = file.getFileName().toString();
        var title = extractTitle(file);
        var sourceUrl = GITHUB_BASE.formatted(props.ref(), filename);
        var relativePath = docsDir.relativize(file).toString();
        var opts = options(docsDir);

        List<DocSection> sections = List.of();
        try {
            Document ast = asciidoctor.loadFile(file.toFile(), opts);
            if (ast == null) {
                throw new IOException("asciidoctorj returned null AST for " + filename);
            }
            sections = sectionize(ast);
        } catch (RuntimeException e) {
            log.warn(
                    "AST parse failed for {} ({}); falling back to flat text",
                    filename,
                    e.toString());
        }

        String text =
                sections.isEmpty()
                        ? flatText(file, filename, opts)
                        : sections.stream()
                                .map(DocSection::text)
                                .collect(Collectors.joining("\n\n"));

        log.debug("Loaded {}: {} chars, {} sections", filename, text.length(), sections.size());
        return new LoadedDoc(relativePath, title, text, sourceUrl, sections);
    }

    private Options options(Path docsDir) {
        var attrs =
                Attributes.builder()
                        .attribute("env-github", "")
                        .attribute("source-highlighter", "")
                        .build();
        return Options.builder()
                .safe(SafeMode.UNSAFE)
                .baseDir(docsDir.toFile())
                .attributes(attrs)
                .toFile(false)
                .build();
    }

    /**
     * Flattens the whole file to text (the pre-Part-B path) — used only when the AST walk is empty.
     */
    private String flatText(Path file, String filename, Options opts) throws IOException {
        var html = asciidoctor.convertFile(file.toFile(), opts);
        if (html == null) {
            throw new IOException("asciidoctorj returned null for " + filename);
        }
        return Jsoup.parse(html).text();
    }

    /**
     * One {@link DocSection} per top-level ({@code ==}) section, anchored by its heading slug;
     * subsections are folded into their parent's text (rendered inline by {@code getContent()}),
     * not given their own anchor. Any preamble before the first heading is an anchorless leading
     * section.
     *
     * <p><b>Why section-level, not per-block:</b> AsciidoctorJ's {@code getContent()} on a bare
     * list node ({@code ulist}/{@code olist}/{@code dlist}) inflates pathologically — a 3-item list
     * in a 3 KB file rendered ~900 KB, exploding a whole doc 200×. Rendering at the
     * section/preamble level (a container that lays out its own lists correctly) avoids it
     * entirely; the Part-A text fragment still highlights the exact phrase within the linked
     * section.
     *
     * <p>No sections at all → empty list, so the loader falls back to flat text (anchors are moot).
     */
    private static List<DocSection> sectionize(Document ast) {
        boolean hasSection = ast.getBlocks().stream().anyMatch(Section.class::isInstance);
        if (!hasSection) {
            return List.of();
        }
        var sections = new ArrayList<DocSection>();
        var preamble = new StringBuilder();
        for (StructuralNode node : ast.getBlocks()) {
            if (node instanceof Section section) {
                String heading = strip(section.getTitle());
                String body = strip(render(section));
                String text = body.isEmpty() ? heading : (heading + "\n" + body).strip();
                sections.add(new DocSection(GithubAnchor.slug(heading), text));
            } else {
                // With sections present, document-level non-section blocks are the preamble — a
                // container context that renders its children correctly.
                preamble.append(render(node)).append('\n');
            }
        }
        String pre = strip(preamble.toString());
        if (!pre.isEmpty()) {
            sections.add(0, new DocSection("", pre));
        }
        return sections;
    }

    /**
     * Renders a SECTION or preamble container to HTML — never a bare list/leaf block (see above).
     */
    private static String render(StructuralNode container) {
        Object content = container.getContent();
        return content == null ? "" : content.toString();
    }

    private static String strip(@org.jspecify.annotations.Nullable String html) {
        return html == null || html.isEmpty() ? "" : Jsoup.parse(html).text().strip();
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
