package com.devrag.eval;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.type.TypeReference;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Loads the {@code docs/eval/questions.yaml} golden set (ADR-018). Reads from a {@link Path} (a
 * repo doc artifact, not a classpath resource). Jackson 3 ({@code tools.jackson}) YAML; {@code
 * readValue} throws an unchecked {@code JacksonException}, so no checked handling.
 */
@Slf4j
public class EvalQuestionLoader {

    private static final YAMLMapper MAPPER = YAMLMapper.builder().build();

    public List<EvalQuestion> load(Path file) {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Golden set not found: " + file.toAbsolutePath());
        }
        List<EvalQuestion> questions =
                MAPPER.readValue(file.toFile(), new TypeReference<List<EvalQuestion>>() {});
        validateShape(questions, file);
        log.info("Loaded {} eval questions from {}", questions.size(), file);
        return questions;
    }

    /**
     * Loads, then cross-checks every {@code goldenSourceId} against the known corpus file set and
     * <em>warns</em> on misses — a cheap typo guard (a stray id silently yields zero Recall).
     */
    public List<EvalQuestion> load(Path file, Set<String> knownFilePaths) {
        List<EvalQuestion> questions = load(file);
        List<String> unknown = unknownSourceIds(questions, knownFilePaths);
        if (!unknown.isEmpty()) {
            log.warn(
                    "Golden set references {} source id(s) absent from the corpus — Recall is"
                            + " unreachable for these (typo in goldenSourceIds?): {}",
                    unknown.size(),
                    unknown);
        }
        return questions;
    }

    /** Distinct {@code goldenSourceIds} not present in the corpus file set. */
    public static List<String> unknownSourceIds(
            List<EvalQuestion> questions, Set<String> knownFilePaths) {
        return questions.stream()
                .flatMap(q -> q.goldenSourceIds().stream())
                .distinct()
                .filter(id -> !knownFilePaths.contains(id))
                .toList();
    }

    private static void validateShape(List<EvalQuestion> questions, Path file) {
        if (questions.isEmpty()) {
            throw new IllegalStateException("Golden set is empty: " + file);
        }
        for (EvalQuestion q : questions) {
            if (q.question() == null || q.question().isBlank()) {
                throw new IllegalStateException(
                        "Golden set has a question with blank text: " + file);
            }
            if (q.goldenSourceIds() == null || q.goldenSourceIds().isEmpty()) {
                throw new IllegalStateException(
                        "Question has no goldenSourceIds: \"" + q.question() + "\"");
            }
        }
    }
}
