package com.devrag.ingestion.git;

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
public class QuarkusDocsCloner {

    private static final String REPO_URL = "https://github.com/quarkusio/quarkus.git";
    private static final String DOCS_SPARSE_PATH = "docs/src/main/asciidoc";

    private final QuarkusDocsProperties props;

    public QuarkusDocsCloner(QuarkusDocsProperties props) {
        this.props = props;
    }

    /** Returns path to the docs/src/main/asciidoc directory, cloning the repo if needed. */
    public Path fetch() throws IOException, InterruptedException {
        var workDir = workDir();
        var docsDir = workDir.resolve(DOCS_SPARSE_PATH);

        if (Files.exists(docsDir)) {
            try (var entries = Files.list(docsDir)) {
                if (entries.findFirst().isPresent()) {
                    log.info("Quarkus docs already cloned at {}", docsDir);
                    return docsDir;
                }
            }
        }

        Files.createDirectories(workDir.getParent());
        log.info("Cloning quarkus@{} (sparse, docs only) …", props.ref());

        run(
                List.of(
                        "git",
                        "clone",
                        "--depth",
                        "1",
                        "--branch",
                        props.ref(),
                        "--filter=blob:none",
                        "--sparse",
                        REPO_URL,
                        workDir.toString()),
                java.util.Objects.requireNonNull(workDir.getParent()));

        run(List.of("git", "sparse-checkout", "set", DOCS_SPARSE_PATH), workDir);

        log.info("Clone complete → {}", docsDir);
        return docsDir;
    }

    private Path workDir() {
        return Path.of(System.getProperty("java.io.tmpdir"), "devrag-corpus", props.ref());
    }

    private void run(List<String> cmd, Path dir) throws IOException, InterruptedException {
        var proc =
                new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        var out = new String(proc.getInputStream().readAllBytes());
        int exit = proc.waitFor();
        if (exit != 0) {
            throw new IOException("git command failed (exit=" + exit + "): " + out);
        }
        if (!out.isBlank() && log.isDebugEnabled()) {
            log.debug("git: {}", out.trim());
        }
    }
}
