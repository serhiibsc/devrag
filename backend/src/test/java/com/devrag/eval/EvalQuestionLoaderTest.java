package com.devrag.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class EvalQuestionLoaderTest {

    private final EvalQuestionLoader loader = new EvalQuestionLoader();

    /** Repo-root doc artifact; tests run from backend/, so walk up to find it (robust to cwd). */
    private static Path goldenSet() {
        Path start = Path.of("").toAbsolutePath();
        for (Path p = start; p != null; p = p.getParent()) {
            Path candidate = p.resolve("docs/eval/questions.yaml");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("docs/eval/questions.yaml not found from " + start);
    }

    @Test
    void parsesGoldenSetWithRequiredFields() {
        List<EvalQuestion> questions = loader.load(goldenSet());

        assertThat(questions).hasSizeGreaterThanOrEqualTo(15);
        assertThat(questions)
                .allSatisfy(
                        q -> {
                            assertThat(q.question()).isNotBlank();
                            assertThat(q.goldenSourceIds()).isNotEmpty();
                            assertThat(q.goldenSourceIds())
                                    .allSatisfy(id -> assertThat(id).endsWith(".adoc"));
                        });
    }

    @Test
    void coversAblationAxes_compositionalAndReferenceAnswers() {
        List<EvalQuestion> questions = loader.load(goldenSet());

        long compositional =
                questions.stream().filter(q -> q.goldenSourceIds().size() >= 2).count();
        long withAnswer = questions.stream().filter(q -> q.goldenAnswer() != null).count();

        // Multihop axis needs ≥2-file questions (else the decomposer always bypasses, ADR-014);
        // faithfulness axis (Day 10) needs reference answers.
        assertThat(compositional).isGreaterThanOrEqualTo(3);
        assertThat(withAnswer).isGreaterThanOrEqualTo(5);
    }

    @Test
    void unknownSourceIds_flagsIdsAbsentFromCorpus() {
        var withTypo =
                new EvalQuestion("q1", List.of("datasource.adoc", "typo-not-real.adoc"), null);
        var clean = new EvalQuestion("q2", List.of("kafka.adoc"), null);
        Set<String> corpus = Set.of("datasource.adoc", "kafka.adoc", "rest.adoc");

        assertThat(EvalQuestionLoader.unknownSourceIds(List.of(withTypo, clean), corpus))
                .containsExactly("typo-not-real.adoc");
    }
}
