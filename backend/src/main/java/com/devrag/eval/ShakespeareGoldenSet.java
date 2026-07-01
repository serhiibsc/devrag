package com.devrag.eval;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import tools.jackson.core.type.TypeReference;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Loads {@code docs/eval/shakespeare.yaml} (ADR-017 §C) and locates the committed repo artifacts
 * the Shakespeare eval reads ({@code data/folger}, the golden set) by walking up from the working
 * directory — both the CI golden-set guard and the {@code @Tag("eval")} harness run from {@code
 * backend/}. Jackson 3 ({@code tools.jackson}) YAML; {@code readValue} throws an unchecked
 * exception.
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
        Path start = Path.of("").toAbsolutePath();
        for (Path p = start; p != null; p = p.getParent()) {
            Path candidate = p.resolve(relativePath);
            if (Files.exists(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException(relativePath + " not found walking up from " + start);
    }
}
