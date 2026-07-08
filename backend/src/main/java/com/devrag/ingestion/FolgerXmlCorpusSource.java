package com.devrag.ingestion;

import com.devrag.common.CorpusIds;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Folger Shakespeare drama loader — {@code CorpusSource} impl #2 (ADR-017 D12.6), validating the
 * D8.1 seam against a genuinely different source format (committed TEI XML vs Quarkus AsciiDoc).
 * Reads every {@code .xml} play under {@code ingest.drama.dir} (default {@code data/folger}) and
 * parses each via {@link FolgerTeiParser} into one {@link RawCorpusDocument} per speech. {@code
 * corpusId() = "drama"}.
 */
@Slf4j
@Component
@Profile({"produce", "consume"})
class FolgerXmlCorpusSource implements CorpusSource {

    private static final YAMLMapper YAML = YAMLMapper.builder().build();

    private final Path dramaDir;
    private final FolgerTeiParser parser = new FolgerTeiParser();

    FolgerXmlCorpusSource(@Value("${ingest.drama.dir:data/folger}") Path dramaDir) {
        this.dramaDir = dramaDir;
    }

    @Override
    public String corpusId() {
        return CorpusIds.DRAMA;
    }

    @Override
    public List<RawCorpusDocument> load() {
        var dir = resolveDir();
        List<Path> files;
        try (var stream = Files.list(dir)) {
            files =
                    stream.filter(p -> p.getFileName().toString().endsWith(".xml"))
                            .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                            .toList();
        } catch (IOException e) {
            throw new IllegalStateException("Cannot list drama corpus dir " + dir, e);
        }
        if (files.isEmpty()) {
            log.warn("No .xml plays found in {} — drama corpus is empty", dir);
        }

        var docs = new ArrayList<RawCorpusDocument>();
        for (var file : files) {
            var playFile = file.getFileName().toString();
            try (InputStream in = Files.newInputStream(file)) {
                var parsed = parser.parse(in, playFile);
                docs.addAll(parsed);
                log.info("Parsed {} → {} documents", playFile, parsed.size());
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read drama play " + file, e);
            }
        }
        log.info("Folger drama corpus: {} documents from {} plays", docs.size(), files.size());
        docs.addAll(loadDescriptions(dir));
        return docs;
    }

    /**
     * Loads the optional {@code descriptions.yaml} editorial blurbs (author / play / character) so
     * grounded "who is X" / "what is &lt;play&gt; about" questions have something to cite — the
     * primary-text speeches are unchanged. A character blurb is tagged with the (uppercased)
     * speaker name so a character-filtered query still retrieves it; author/play blurbs carry no
     * character and are found semantically. Absent or unparseable → no blurbs (the speeches stand
     * alone).
     */
    private List<RawCorpusDocument> loadDescriptions(Path dir) {
        var file = dir.resolve("descriptions.yaml");
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        List<DescriptionEntry> entries;
        try {
            entries = YAML.readValue(file.toFile(), new TypeReference<List<DescriptionEntry>>() {});
        } catch (RuntimeException e) {
            log.warn("could not parse {} — skipping drama descriptions: {}", file, e.getMessage());
            return List.of();
        }
        var docs = new ArrayList<RawCorpusDocument>();
        for (int i = 0; i < entries.size(); i++) {
            DescriptionEntry e = entries.get(i);
            var meta = new HashMap<String, Object>();
            meta.put("file_path", "descriptions#" + i + "-" + e.slug());
            if (e.play() != null) {
                meta.put("play", e.play());
            }
            if (e.character() != null) {
                meta.put("character", e.character().toUpperCase(Locale.ROOT));
            }
            meta.put("source", e.source());
            meta.put("title", e.title());
            meta.put("line_type", "description");
            meta.put("sensitivity", "low");
            docs.add(new RawCorpusDocument(e.text().strip(), meta));
        }
        log.info("Folger drama descriptions: {} editorial blurbs from {}", docs.size(), file);
        return docs;
    }

    record DescriptionEntry(
            @Nullable String scope,
            @Nullable String play,
            @Nullable String character,
            String title,
            String source,
            String text) {
        String slug() {
            String base = "shakespeare";
            if (character != null) {
                base = character;
            } else if (play != null) {
                base = play;
            }
            return base.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        }
    }

    /**
     * Resolves {@code dramaDir} against the working directory, walking up to find it when relative
     * (a produce run may start from the repo root or {@code backend/}); mirrors the eval harness's
     * golden-set lookup.
     */
    private Path resolveDir() {
        if (Files.isDirectory(dramaDir)) {
            return dramaDir;
        }
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent()) {
            var candidate = p.resolve(dramaDir);
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
        }
        return dramaDir; // not found — let load() fail loudly with the original path
    }
}
