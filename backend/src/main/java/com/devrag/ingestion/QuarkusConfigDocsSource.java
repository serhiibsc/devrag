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
 * generated at Quarkus build time and absent from a git clone (so the prose alone can't answer
 * "what's the default of {@code quarkus.http.port}?"). Pre-built into a committed JSONL by {@code
 * scripts/build_quarkus_config.py}; each extension becomes one {@link RawCorpusDocument} in the
 * same {@code quarkus} corpus, one {@link DocSection} per property so "default of X" ranks that
 * property first. Synthetic {@code file_path} ({@code _config/<section>.adoc}) is not a real .adoc
 * name, so it never counts as a Recall@K golden hit.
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
        var file = resolve(configFile);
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
        // source = the fragment-less base URL; the Chunker appends #<property-anchor> per chunk.
        var meta =
                Map.<String, Object>of(
                        "file_path",
                        "_config/" + cs.section() + ".adoc",
                        "source",
                        cs.url(),
                        "title",
                        "Quarkus configuration: " + cs.title(),
                        "quarkus_ref",
                        props.ref(),
                        "sensitivity",
                        "low");
        // One DocSection per property → the Chunker emits one focused chunk per property.
        var sections =
                cs.properties().stream().map(p -> new DocSection(p.anchor(), p.text())).toList();
        // Non-blank text for the Chunker's blank-guard; the section-aware path chunks per property.
        var text =
                cs.title()
                        + "\n"
                        + cs.properties().stream()
                                .map(ConfigProperty::text)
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
            var candidate = p.resolve(configFile);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return configFile; // not found — load() logs + skips
    }
}
