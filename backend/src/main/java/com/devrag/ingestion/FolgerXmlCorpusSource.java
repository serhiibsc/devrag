package com.devrag.ingestion;

import com.devrag.common.CorpusIds;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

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
        Path dir = resolveDir();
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
        for (Path file : files) {
            String playFile = file.getFileName().toString();
            try (InputStream in = Files.newInputStream(file)) {
                List<RawCorpusDocument> parsed = parser.parse(in, playFile);
                docs.addAll(parsed);
                log.info("Parsed {} → {} documents", playFile, parsed.size());
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read drama play " + file, e);
            }
        }
        log.info("Folger drama corpus: {} documents from {} plays", docs.size(), files.size());
        return docs;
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
            Path candidate = p.resolve(dramaDir);
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
        }
        return dramaDir; // not found — let load() fail loudly with the original path
    }
}
