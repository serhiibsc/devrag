package com.devrag.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.devrag.DevRagApplication;
import com.devrag.agent.RagService;
import com.devrag.common.QueryRequest;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.core.type.TypeReference;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Behavioural-robustness eval ({@code @Tag("eval")} → excluded from CI). Runs a curated set of HARD
 * questions — multi-part / false-premise, named-conversation outcomes, out-of-corpus — through the
 * PRODUCTION answer path ({@link RagService#answer}, i.e. the real router / decomposer / filter /
 * grounding prompts) and checks the OUTCOME BEHAVIOUR deterministically: an {@code "answer"} case
 * must produce a grounded, cited answer (not a refusal); a {@code "refuse"} case must produce an
 * answer starting with the refusal sentence (an optional scope redirect may follow) with no
 * citations. This is the guard that would have caught the three prompt bugs (single-corpus persona,
 * all-or-nothing grounding, over-eager filter-drop) before a demo — see DRILLS "Prompt-scoped
 * failures".
 *
 * <p>Preconditions (same as {@link ShakespeareEvalTest}): local Qdrant with the drama {@code
 * devrag_drama_1024} and Quarkus {@code devrag_bge_m3_1024} collections ingested, Ollama serving
 * {@code bge-m3}, and {@code ANTHROPIC_API_KEY}. Run (the {@code @Tag("eval")} tests are excluded
 * unless {@code -PrunEval} is passed): {@code ./gradlew :backend:test --tests
 * 'com.devrag.eval.RobustnessEvalTest' -Deval.date=YYYY-MM-DD -PrunEval}.
 */
@Tag("eval")
class RobustnessEvalTest {

    private final Logger log = LoggerFactory.getLogger(RobustnessEvalTest.class);

    private static final String REFUSAL = "The provided sources do not cover this topic.";
    private static final YAMLMapper YAML = YAMLMapper.builder().build();

    @Test
    void behaviouralRobustness() {
        var date = ResultsWriter.requireDate();
        requireAnthropicKey();
        var yaml = ShakespeareGoldenSet.locate("docs/eval/robustness.yaml");
        var questions = load(yaml);

        var rows = new ArrayList<Row>();
        try (ConfigurableApplicationContext ctx = boot()) {
            var rag = ctx.getBean(RagService.class);
            var chatClient = ctx.getBean(ChatClient.class);
            for (var q : questions) {
                var row = probe(rag, chatClient, q);
                rows.add(row);
                log.info(
                        "robustness corpus={} expect={} refused={} cites={} pass={} q='{}'",
                        q.corpus(),
                        q.expect(),
                        row.refused(),
                        row.citations(),
                        row.pass(),
                        q.question());
            }
        }

        var written = write(experimentsDir(yaml), date, rows);
        long passed = rows.stream().filter(Row::pass).count();
        log.info("robustness eval written to {} ({}/{} passed)", written, passed, rows.size());

        var failures =
                rows.stream().filter(r -> !r.pass() && !r.optional()).map(Row::question).toList();
        assertThat(failures)
                .as(
                        "required robustness cases that missed their expected behaviour (see %s)",
                        written)
                .isEmpty();
    }

    /** One case through the production pipeline; behaviour scored deterministically. */
    private Row probe(RagService rag, ChatClient chatClient, RobustnessEvalQuestion q) {
        var resp =
                rag.answer(new QueryRequest(q.question(), null).withCorpus(q.corpus()), chatClient);
        String answer = resp.answer() == null ? "" : resp.answer().strip();
        // Prefix match: a refusal starts with the exact sentence; a short scope redirect ("…but I
        // can tell you about Macbeth") may follow it.
        boolean refused = answer.regionMatches(true, 0, REFUSAL, 0, REFUSAL.length());
        int cites = resp.citations() == null ? 0 : resp.citations().size();
        // An "answer" case must produce a grounded (cited) non-refusal; a "refuse" case an answer
        // starting with the refusal sentence, with no citations.
        boolean pass =
                "refuse".equalsIgnoreCase(q.expect())
                        ? (refused && cites == 0)
                        : (!refused && cites > 0);
        return new Row(q.question(), q.corpus(), q.expect(), refused, cites, pass, q.isOptional());
    }

    private record Row(
            String question,
            String corpus,
            String expect,
            boolean refused,
            int citations,
            boolean pass,
            boolean optional) {}

    /** Table symbol: pass ✓, an optional (ceiling) miss ~, a required miss ✗. */
    private static String symbol(Row r) {
        if (r.pass()) {
            return "✓";
        }
        return r.optional() ? "~" : "✗";
    }

    private static Path write(Path experimentsDir, String date, List<Row> rows) {
        long reqTotal = rows.stream().filter(r -> !r.optional()).count();
        long reqPassed = rows.stream().filter(r -> !r.optional() && r.pass()).count();
        long optTotal = rows.stream().filter(Row::optional).count();
        long optPassed = rows.stream().filter(r -> r.optional() && r.pass()).count();
        var md = new StringBuilder();
        md.append("# DevRAG behavioural-robustness eval — ").append(date).append("\n\n");
        md.append("Required (the gate): ")
                .append(reqPassed)
                .append('/')
                .append(reqTotal)
                .append(" matched their expected behaviour. Optional ceiling cases: ")
                .append(optPassed)
                .append('/')
                .append(optTotal)
                .append(
                        " — tracked, not gating. Production answer path (router, decomposer, filter,")
                .append(" grounding); `answer` = grounded + cited non-refusal, `refuse` = starts")
                .append(" with the refusal sentence (a scope redirect may follow), no citations.")
                .append(" `~` = an optional (ceiling) miss.\n\n");
        md.append("| corpus | expect | opt | refused | cites | pass | question |\n");
        md.append("|---|---|:-:|---:|---:|:-:|---|\n");
        for (var r : rows) {
            md.append("| ")
                    .append(r.corpus())
                    .append(" | ")
                    .append(r.expect())
                    .append(" | ")
                    .append(r.optional() ? "opt" : "")
                    .append(" | ")
                    .append(r.refused() ? "yes" : "no")
                    .append(" | ")
                    .append(r.citations())
                    .append(" | ")
                    .append(symbol(r))
                    .append(" | ")
                    .append(r.question())
                    .append(" |\n");
        }
        var out = experimentsDir.resolve("robustness-" + date + ".md");
        try {
            Files.createDirectories(experimentsDir);
            Files.writeString(out, md.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to write " + out, e);
        }
        return out;
    }

    private static List<RobustnessEvalQuestion> load(Path yaml) {
        if (!Files.isRegularFile(yaml)) {
            throw new IllegalArgumentException("robustness golden set not found: " + yaml);
        }
        return YAML.readValue(yaml.toFile(), new TypeReference<List<RobustnessEvalQuestion>>() {});
    }

    private static Path experimentsDir(Path yaml) {
        // yaml = .../docs/eval/robustness.yaml → .../docs → .../docs/experiments
        return yaml.getParent().getParent().resolve("experiments");
    }

    private static void requireAnthropicKey() {
        var key = System.getenv("ANTHROPIC_API_KEY");
        if (key == null || key.isBlank() || "placeholder".equals(key)) {
            throw new IllegalStateException(
                    "ANTHROPIC_API_KEY is not set — export it before the eval:"
                            + " export ANTHROPIC_API_KEY=$(grep '^ANTHROPIC_API_KEY=' .env | cut -d= -f2-)");
        }
    }

    /**
     * Production pipeline (router / decomposer / filter all on); bge-m3 scores below the 0.5 floor.
     */
    private static ConfigurableApplicationContext boot() {
        return new SpringApplicationBuilder(DevRagApplication.class)
                .profiles("local")
                .properties(
                        "spring.main.web-application-type=none", "app.rag.similarity-threshold=0")
                .run();
    }
}
