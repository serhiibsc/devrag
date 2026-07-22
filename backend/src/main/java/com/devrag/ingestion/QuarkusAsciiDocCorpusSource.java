package com.devrag.ingestion;

import com.devrag.ingestion.git.QuarkusDocsCloner;
import com.devrag.ingestion.parse.AsciiDocLoader;
import com.devrag.ingestion.parse.CorpusFilter;
import com.devrag.ingestion.parse.LoadedDoc;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * {@code CorpusSource} impl #1: the Quarkus AsciiDoc head. Runs the {@code QuarkusDocsCloner →
 * CorpusFilter → AsciiDocLoader} chain, mapping each {@link LoadedDoc} to a {@link
 * RawCorpusDocument} ({@code sensitivity=low}). Clone/filter failures abort; an unparseable file is
 * skipped with a warning.
 */
@Slf4j
@Component
@Profile({"produce", "consume"})
public class QuarkusAsciiDocCorpusSource implements CorpusSource {

    private final QuarkusDocsCloner cloner;
    private final CorpusFilter filter;
    private final AsciiDocLoader loader;
    private final QuarkusDocsProperties props;
    private final QuarkusConfigDocsSource configDocs;

    public QuarkusAsciiDocCorpusSource(
            QuarkusDocsCloner cloner,
            CorpusFilter filter,
            AsciiDocLoader loader,
            QuarkusDocsProperties props,
            QuarkusConfigDocsSource configDocs) {
        this.cloner = cloner;
        this.filter = filter;
        this.loader = loader;
        this.props = props;
        this.configDocs = configDocs;
    }

    @Override
    public String corpusId() {
        return "quarkus";
    }

    @Override
    public List<RawCorpusDocument> load() {
        Path docsDir;
        try {
            docsDir = cloner.fetch();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("docs clone interrupted", e);
        } catch (IOException e) {
            throw new IllegalStateException("docs clone failed", e);
        }

        List<Path> files;
        try {
            files = filter.findFiles(docsDir);
        } catch (IOException e) {
            throw new IllegalStateException("corpus filter failed", e);
        }

        var docs = new ArrayList<RawCorpusDocument>(files.size());
        int skipped = 0;
        for (var file : files) {
            try {
                docs.add(toRaw(loader.load(file, docsDir)));
            } catch (Exception e) {
                skipped++;
                log.warn("Skipping {}: {}", file.getFileName(), e.getMessage());
            }
        }

        // Merge the config-reference tables into the same corpus (the config-default gap).
        docs.addAll(configDocs.load());

        log.info("Quarkus corpus loaded: {} docs, {} skipped", docs.size(), skipped);
        return docs;
    }

    private RawCorpusDocument toRaw(LoadedDoc doc) {
        var meta = new HashMap<String, Object>();

        meta.put("file_path", doc.filePath());
        meta.put("source", doc.sourceUrl());
        meta.put("title", doc.title());
        meta.put("quarkus_ref", props.ref());
        meta.put("sensitivity", "low");

        return new RawCorpusDocument(doc.text(), Map.copyOf(meta), doc.sections());
    }
}
