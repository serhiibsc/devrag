package com.devrag.ingestion;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Supplements the Quarkus corpus with the config <em>reference</em> — the property→default tables
 * that are generated at Quarkus build time and therefore absent from a git clone (so the AsciiDoc
 * prose alone can't answer "what's the default of {@code quarkus.http.port}?", the config-default
 * gap). The data is pre-built from quarkus.io's all-config page into a committed JSONL by {@code
 * scripts/build_quarkus_config.py}; here it becomes one {@link RawCorpusDocument} per extension,
 * tagged into the SAME {@code quarkus} corpus (same collection) so config chunks are retrieved
 * alongside the prose. Each property becomes its own {@link DocSection} (one chunk per property via
 * the {@code Chunker}'s section-aware path) — a 100%-signal embedding, so a precise "default of X"
 * query ranks the right chunk #1 instead of a diluted 400-property blob. {@code source} is the
 * fragment-less base URL; the Chunker appends {@code #<property-anchor>} per chunk (the exact
 * quarkus.io deep-link). {@code file_path} is a synthetic {@code _config/<section>.adoc} — unique
 * for the deterministic point id, and it deliberately does NOT match the Recall@K golden set (real
 * .adoc file names), so config chunks add coverage without being scored as golden hits.
 */
@Slf4j
@Component
@Profile({"produce", "consume"})
class QuarkusConfigDocsSource {

    private record ConfigSection(
            String section, String title, String url, List<ConfigProperty> properties) {}

    private record ConfigProperty(String anchor, String text) {}

    private final Path configFile;
    private final QuarkusDocsProperties props;
    private final JsonMapper jsonMapper;

    QuarkusConfigDocsSource(
            @Value("${ingest.quarkus.config-file:data/quarkus-config/config-reference.jsonl}")
                    Path configFile,
            QuarkusDocsProperties props,
            JsonMapper jsonMapper) {
        this.configFile = configFile;
        this.props = props;
        this.jsonMapper = jsonMapper;
    }

    /** Loads the config-reference sections, or an empty list when the data file is absent. */
    List<RawCorpusDocument> load() {
        Path file = resolve(configFile);
        if (!Files.isRegularFile(file)) {
            log.warn(
                    "Quarkus config reference not found at {} — skipping (run"
                            + " scripts/build_quarkus_config.py to generate it)",
                    file);
            return List.of();
        }
        var docs = new ArrayList<RawCorpusDocument>();
        try (Stream<String> lines = Files.lines(file, StandardCharsets.UTF_8)) {
            lines.filter(line -> !line.isBlank())
                    .forEach(
                            line ->
                                    docs.add(
                                            toRaw(
                                                    jsonMapper.readValue(
                                                            line, ConfigSection.class))));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read Quarkus config reference " + file, e);
        }
        log.info("Quarkus config reference: {} extension sections loaded", docs.size());
        return docs;
    }

    private RawCorpusDocument toRaw(ConfigSection cs) {
        var meta =
                Map.<String, Object>of(
                        "file_path",
                        "_config/" + cs.section() + ".adoc",
                        "source",
                        cs.url(), // fragment-less base; Chunker appends #<property-anchor> per chunk
                        "title",
                        "Quarkus configuration: " + cs.title(),
                        "quarkus_ref",
                        props.ref(),
                        "sensitivity",
                        "low");
        // One DocSection per property → the Chunker's section-aware path emits one chunk per property
        // (source = base#<anchor>). Each property's row text is a focused, self-contained embedding.
        var sections =
                cs.properties().stream()
                        .map(p -> new DocSection(p.anchor(), p.text()))
                        .toList();
        // Non-blank doc text for the Chunker's blank-guard (the section-aware path chunks per
        // property, not this blob).
        var text =
                cs.title()
                        + "\n"
                        + cs.properties().stream()
                                .map(p -> p.text())
                                .collect(Collectors.joining("\n"));
        return new RawCorpusDocument(text, meta, sections);
    }

    /**
     * Resolves {@code configFile} against the working directory, walking up when relative (a
     * produce run may start from the repo root or {@code backend/}); mirrors {@code
     * FolgerXmlCorpusSource}.
     */
    private static Path resolve(Path configFile) {
        if (Files.isRegularFile(configFile)) {
            return configFile;
        }
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
            Path candidate = p.resolve(configFile);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return configFile; // not found — load() logs + skips
    }
}
