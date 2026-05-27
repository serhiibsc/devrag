package com.devrag.ingestion.parse;

import com.devrag.ingestion.QuarkusDocsProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Profile({"produce", "consume"})
public class CorpusFilter {

    private final QuarkusDocsProperties props;

    public CorpusFilter(QuarkusDocsProperties props) {
        this.props = props;
    }

    /** Returns .adoc files under docsDir, excluding fragments and known non-content files. */
    public List<Path> findFiles(Path docsDir) throws IOException {
        try (var walk = Files.walk(docsDir)) {
            var files =
                    walk.filter(Files::isRegularFile)
                            .filter(p -> p.getFileName().toString().endsWith(".adoc"))
                            .filter(p -> !isExcluded(p.getFileName().toString()))
                            .sorted()
                            .toList();
            log.info("Corpus filter: {} .adoc files selected from {}", files.size(), docsDir);
            return files;
        }
    }

    private boolean isExcluded(String filename) {
        var prefixes = props.excludePrefixes() != null ? props.excludePrefixes() : List.of("_");
        for (var prefix : prefixes) {
            if (filename.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
