package com.devrag.eval;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import tools.jackson.core.type.TypeReference;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Loads {@code docs/eval/shakespeare.yaml} and locates committed repo artifacts ({@code
 * data/folger}, the golden set) by walking up from the working directory (both the CI guard and the
 * {@code @Tag("eval")} harness run from {@code backend/}). Jackson 3 YAML, unchecked.
 */
public final class ShakespeareGoldenSet {

    private static final YAMLMapper MAPPER = YAMLMapper.builder().build();

    private ShakespeareGoldenSet() {}

    public static List<ShakespeareEvalQuestion> load(Path yaml) {
        if (!Files.isRegularFile(yaml)) {
            throw new IllegalArgumentException("Shakespeare golden set not found: " + yaml);
        }
        return MAPPER.readValue(
                yaml.toFile(), new TypeReference<List<ShakespeareEvalQuestion>>() {});
    }

    /** Walk up from the working directory to find a repo-relative path; throws if absent. */
    public static Path locate(String relativePath) {
        var start = Path.of("").toAbsolutePath();
        for (Path p = start; p != null; p = p.getParent()) {
            var candidate = p.resolve(relativePath);
            if (Files.exists(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException(relativePath + " not found walking up from " + start);
    }
}
