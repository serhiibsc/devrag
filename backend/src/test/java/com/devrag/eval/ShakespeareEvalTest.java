package com.devrag.eval;

import com.devrag.DevRagApplication;
import com.devrag.agent.CorpusKeys;
import com.devrag.agent.RoutingKeys;
import com.devrag.agent.internal.routing.PreRetrievalPlanner;
import com.devrag.common.CorpusIds;
import com.devrag.retrieval.FilterSpec;
import com.devrag.retrieval.RetrievalService;
import com.devrag.retrieval.RetrievedChunk;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Shakespeare multi-arm citation/cost eval (ADR-017 §C). Each arm answers the {@code
 * shakespeare.yaml} golden set under a uniform structured-output contract — an {@link EvalAnswer}
 * {@code (play, ftln, quote)} forced via {@link BeanOutputConverter} — then the citation is scored
 * <em>deterministically</em> against {@link FtlnIndex} (no LLM judge). The arms:
 *
 * <ol>
 *   <li><b>sonnet-no-rag</b> — frontier model answering from memory (no retrieval): produces real
 *       quotes but typically fabricates the FTLN → low citation accuracy. The baseline.
 *   <li><b>opus-no-rag / fable-no-rag</b> — bigger models from memory: does scale make FTLNs
 *       memorizable? (Pre-empts the "weak baseline" objection — the memory column should stay ~0%
 *       up to the most capable model available.)
 *   <li><b>haiku-rag</b> — cheap model + retrieved drama context: cites a real FTLN whose speech
 *       contains the quote → high accuracy, lower cost. <b>The headline.</b>
 *   <li><b>opus-rag</b> — frontier + RAG: does a bigger answer model lift correctness?
 *   <li><b>fable-rag</b> — Anthropic's most capable model (Claude Fable 5) + RAG, the ceiling.
 *       Priced at 2× Opus (~$1–2 for the full 38-question run); thinking is always on (never send a
 *       thinking or temperature parameter — the local profile already omits both).
 * </ol>
 *
 * <p>One context boot; the answer model is overridden <em>per call</em> via {@link
 * AnthropicChatOptions} so the Haiku helpers (classifier/router) stay on their configured model.
 * RAG arms retrieve through the production planner→retriever with {@code corpus=drama} pinned and
 * the {@code character} metadata filter applied — the real UI workflow, and decisive for recall:
 * semantic-only retrieval over archaic verse is ~13%@8, the filter lifts it to ~79%@8 (see {@link
 * #retrievalRecallDiagnostic()}). The similarity floor is dropped to 0 (the prod 0.5 is
 * OpenAI-calibrated; bge-m3 drama scores sit below it).
 *
 * <p>{@code @Tag("eval")} → excluded from CI. Preconditions (user-run): local Qdrant with the
 * {@code devrag_drama_1024} collection ingested (Step C) <em>and</em> the Quarkus {@code
 * devrag_bge_m3_1024} collection (EmbedDimGuard asserts it at boot), Ollama serving {@code bge-m3},
 * and an Anthropic API key. Run: {@code ./gradlew :backend:test --tests
 * 'com.devrag.eval.ShakespeareEvalTest' -Deval.date=YYYY-MM-DD -PrunEval --no-configuration-cache}
 * (the {@code eval.*} forwarding runs at config phase — see DRILLS "configuration cache"). Add
 * {@code -Deval.hybrid=true} to retrieve hybrid from {@code devrag_drama_1024_h} (requires the
 * hybrid re-ingest — ADR-017 D3); the results header records which mode ran.
 */
@Tag("eval")
class ShakespeareEvalTest {

    private final Logger log = LoggerFactory.getLogger(ShakespeareEvalTest.class);

    // topK kept generous so the answering line is in context for hard paraphrases; cost stays
    // cents.
    private static final int TOP_K = 8;
    private static final String CORPUS_REF =
            "Folger Shakespeare — 7 plays (`data/folger`), `devrag_drama_1024` (bge-m3, local Ollama)."
                    + " RAG arms retrieve corpus=drama with the `character` metadata filter (the real"
                    + " UI workflow); semantic-only recall@8 is ~13%, the filter lifts it to ~79%";

    /** Appended to the corpus line when the run retrieved hybrid ({@code -Deval.hybrid=true}). */
    private static final String HYBRID_REF_SUFFIX =
            ". HYBRID run: retrieval from `devrag_drama_1024_h` (dense + BM25 sparse, server-side"
                    + " RRF, no cosine floor — ADR-017 D3)";

    /**
     * model = answer model id; in/out = list price USD per 1M tokens (for the cost column). Source:
     * Anthropic list pricing as of 2026-07-08 (verified against the published price list) —
     * deliberately LIST price, not promos: Sonnet 5 has an intro $2/$10 discount through
     * 2026-08-31, which would silently drift the cost column when it lapses.
     */
    private record Arm(String label, String model, boolean rag, double inPrice, double outPrice) {}

    private static final List<Arm> ARMS =
            List.of(
                    new Arm("sonnet-no-rag", "claude-sonnet-5", false, 3.0, 15.0),
                    new Arm("opus-no-rag", "claude-opus-4-8", false, 5.0, 25.0),
                    new Arm("fable-no-rag", "claude-fable-5", false, 10.0, 50.0),
                    new Arm("haiku-rag", "claude-haiku-4-5", true, 1.0, 5.0),
                    new Arm("opus-rag", "claude-opus-4-8", true, 5.0, 25.0),
                    new Arm("fable-rag", "claude-fable-5", true, 10.0, 50.0));

    /**
     * The arm's structured answer — forced via {@link BeanOutputConverter}, so no regex parsing.
     */
    public record EvalAnswer(String play, Integer ftln, String quote) {}

    private static final BeanOutputConverter<EvalAnswer> CONVERTER =
            new BeanOutputConverter<>(EvalAnswer.class);

    private static final String MEMORY_SYSTEM =
            """
            You are a Shakespeare scholar. Answer the question from your own knowledge.
            Identify the play and the Folger Through Line Number (FTLN) of the line you cite. For the
            quote, give ONE line exactly as Shakespeare wrote it — verbatim, no paraphrasing,
            modernizing, or combining of lines.
            """;

    private static final String RAG_SYSTEM =
            """
            You are a Shakespeare scholar. Use ONLY the supplied passages to answer the question.
            Each passage is labeled [play=… | FTLN=… | speaker=…].
            Choose the SINGLE passage that answers the question; return its play and its FTLN. For the
            quote, copy ONE line VERBATIM from that passage — the exact words in order, a contiguous
            run of the passage text, with no paraphrasing, modernizing, combining of lines, or added
            words.
            """;

    @Test
    void runCitationCostEval() {
        var date = ResultsWriter.requireDate(); // D9.4: -Deval.date required, no now()
        requireAnthropicKey(); // fail fast, not after a 1-min boot + 38 × 401s
        var dramaDir = ShakespeareGoldenSet.locate("data/folger");
        var yaml = ShakespeareGoldenSet.locate("docs/eval/shakespeare.yaml");
        var index = FtlnIndex.fromDir(dramaDir);
        var questions = ShakespeareGoldenSet.load(yaml);

        // -Deval.hybrid=true → RAG arms retrieve hybrid (dense+BM25, RRF) from devrag_drama_1024_h
        // through the production path — the post-D3 re-run. Default stays dense for comparability.
        boolean hybrid = Boolean.getBoolean("eval.hybrid");
        var corpusRef = hybrid ? CORPUS_REF + HYBRID_REF_SUFFIX : CORPUS_REF;

        var results = new ArrayList<ShakespeareArmResult>();
        try (ConfigurableApplicationContext ctx = hybrid ? bootHybrid() : boot()) {
            var chatClient = ctx.getBean(ChatClient.class);
            var planner = ctx.getBean(PreRetrievalPlanner.class);
            var retriever = ctx.getBean(DocumentRetriever.class);

            for (var arm : ARMS) {
                log.info("running arm {} (model={}, rag={})", arm.label(), arm.model(), arm.rag());
                var samples = new ArrayList<Sample>();
                for (var q : questions) {
                    var s = probe(arm, chatClient, planner, retriever, index, q);
                    if (s != null) {
                        samples.add(s);
                    }
                }
                if (samples.isEmpty()) {
                    // Every probe failed (e.g. the model rejected a parameter) — a broken arm, not
                    // a
                    // 0% result. Exclude it rather than write a misleading all-zero row.
                    log.warn(
                            "arm {} produced no usable samples (all probes failed) — excluding from"
                                    + " the report",
                            arm.label());
                    continue;
                }
                results.add(aggregate(arm, questions.size(), samples));
            }
        }

        if (results.isEmpty()) {
            throw new IllegalStateException("No arms completed (check infra / API credits above).");
        }
        var written =
                ShakespeareResultsWriter.write(experimentsDir(yaml), date, corpusRef, results);
        log.info("shakespeare eval written to {} ({} arms)", written, results.size());
    }

    /**
     * Free (no-LLM) retrieval-recall probe, DENSE vs HYBRID side by side: for each golden question,
     * is the golden speech (matching play + {@code ftln_start}) in the top-K results? Quantifies
     * whether the RAG arm's ceiling is bounded by retrieval (paraphrased question vs archaic
     * verse), independent of any answer model — and whether hybrid BM25 (ADR-017 D3) lifts that
     * ceiling. Each pass boots the production {@code RetrievalService} (dense → {@code
     * devrag_drama_1024}; hybrid → {@code devrag_drama_1024_h} via {@code
     * app.rag.hybrid.corpora=drama}), so the measurement IS the serving path.
     *
     * <p>Preconditions (user-run): both drama collections ingested. The dense table logs before the
     * hybrid pass, so if {@code _h} is missing you still get dense numbers plus a loud error. Run:
     * {@code -PrunEval --tests '…ShakespeareEvalTest.retrievalRecallDiagnostic'}.
     */
    @Test
    void retrievalRecallDiagnostic() {
        var yaml = ShakespeareGoldenSet.locate("docs/eval/shakespeare.yaml");
        var questions = ShakespeareGoldenSet.load(yaml);
        int[] ks = {8, 20, 40};

        int[] denseRanks;
        try (ConfigurableApplicationContext ctx = boot()) {
            denseRanks = goldenRanks(ctx, questions, "dense");
        }
        logRecall("dense", denseRanks, ks, questions.size());

        int[] hybridRanks;
        try (ConfigurableApplicationContext ctx = bootHybrid()) {
            hybridRanks = goldenRanks(ctx, questions, "hybrid");
        }

        for (int i = 0; i < questions.size(); i++) {
            var q = questions.get(i);
            log.info(
                    "recall Δ play={} golden={} dense-rank={} hybrid-rank={} q='{}'",
                    q.play(),
                    q.goldenFtln(),
                    denseRanks[i],
                    hybridRanks[i],
                    q.question());
        }
        logRecall("dense", denseRanks, ks, questions.size());
        logRecall("hybrid", hybridRanks, ks, questions.size());
    }

    /** Golden rank per question through the booted context's production retrieval path. */
    private int[] goldenRanks(
            ConfigurableApplicationContext ctx,
            List<ShakespeareEvalQuestion> questions,
            String label) {
        var retrieval = ctx.getBean(RetrievalService.class);
        int[] ranks = new int[questions.size()];
        for (int i = 0; i < questions.size(); i++) {
            var q = questions.get(i);
            FilterSpec filter =
                    q.character() != null
                            ? new FilterSpec(List.of(q.character()), null, null, null)
                            : FilterSpec.none();
            var chunks = retrieval.retrieve(q.question(), 40, 0.0, CorpusIds.DRAMA, filter);
            ranks[i] = goldenRank(chunks, q);
            log.info(
                    "recall[{}] play={} golden={} rank={} q='{}'",
                    label,
                    q.play(),
                    q.goldenFtln(),
                    ranks[i],
                    q.question());
        }
        return ranks;
    }

    private void logRecall(String label, int[] ranks, int[] ks, int questionCount) {
        for (int k : ks) {
            int hits = 0;
            for (int rank : ranks) {
                if (rank >= 0 && rank < k) {
                    hits++;
                }
            }
            log.info("RECALL@{} [{}] = {}/{}", k, label, hits, questionCount);
        }
    }

    /** Rank (0-based) of the golden (play, ftln_start) chunk among the retrieved list, or -1. */
    private static int goldenRank(List<RetrievedChunk> chunks, ShakespeareEvalQuestion q) {
        for (int i = 0; i < chunks.size(); i++) {
            var m = chunks.get(i).metadata();
            var fs = m.get("ftln_start");
            var pl = m.get("play");
            if (fs != null
                    && pl != null
                    && FtlnIndex.norm(pl.toString()).equals(FtlnIndex.norm(q.play()))) {
                try {
                    if (Integer.parseInt(fs.toString().trim()) == q.goldenFtln()) {
                        return i;
                    }
                } catch (NumberFormatException ignored) {
                    // non-numeric ftln_start — skip
                }
            }
        }
        return -1;
    }

    /**
     * One question through one arm: structured answer → score against the FtlnIndex ground truth.
     */
    private @Nullable Sample probe(
            Arm arm,
            ChatClient chatClient,
            PreRetrievalPlanner planner,
            DocumentRetriever retriever,
            FtlnIndex index,
            ShakespeareEvalQuestion q) {
        try {
            List<Document> docs =
                    arm.rag() ? retrieveDocs(planner, retriever, q) : List.<Document>of();
            boolean goldenRetrieved = arm.rag() && docs.stream().anyMatch(d -> isGoldenDoc(d, q));

            String system = arm.rag() ? RAG_SYSTEM : MEMORY_SYSTEM;
            String body =
                    arm.rag() ? contextBlock(docs) + "\nQuestion: " + q.question() : q.question();
            // BeanOutputConverter appends a JSON-schema instruction → no fragile regex parsing.
            String user = body + "\n\n" + CONVERTER.getFormat();

            long start = System.nanoTime();
            var response =
                    chatClient
                            .prompt()
                            .options(AnthropicChatOptions.builder().model(arm.model()))
                            .system(system)
                            .user(user)
                            .call()
                            .chatResponse();
            long latencyMs = (System.nanoTime() - start) / 1_000_000;
            String text = response == null ? "" : response.getResult().getOutput().getText();
            var usage = response == null ? null : response.getMetadata().getUsage();
            int inTok = usage == null ? 0 : orZero(usage.getPromptTokens());
            int outTok = usage == null ? 0 : orZero(usage.getCompletionTokens());

            var ans = safeConvert(text);
            String play = ans == null ? null : ans.play();
            Integer ftln = ans == null ? null : ans.ftln();
            String quote = ans == null ? null : ans.quote();

            boolean answered = ftln != null && quote != null && !quote.isBlank();
            // Use the model's stated play when present, else the question's golden play (the
            // question already names it) — fair to both arms.
            String citedPlay = play != null && !play.isBlank() ? play : q.play();
            boolean accurate = ShakespeareMetrics.citationAccurate(citedPlay, ftln, quote, index);
            boolean golden = ShakespeareMetrics.citedGolden(ftln, q.goldenFtln());
            // quote-real is play-scoped to the question's play: a real line, cite or not.
            boolean quoteReal = ShakespeareMetrics.quoteReal(q.play(), quote, index);

            log.info(
                    "arm={} play={} ftln={} acc={} golden={} qReal={} recalled={} ms={} in={} out={}"
                            + " q='{}'",
                    arm.label(),
                    citedPlay,
                    ftln,
                    accurate,
                    golden,
                    quoteReal,
                    goldenRetrieved,
                    latencyMs,
                    inTok,
                    outTok,
                    q.question());
            log.debug("arm={} raw={}", arm.label(), text.replaceAll("\\s+", " "));
            return new Sample(
                    answered,
                    accurate,
                    golden,
                    quoteReal,
                    goldenRetrieved,
                    latencyMs,
                    inTok,
                    outTok);
        } catch (RuntimeException e) {
            log.warn("probe failed arm={} q='{}': {}", arm.label(), q.question(), e.getMessage());
            return null;
        }
    }

    /** Top-K drama passages through the production planner→retriever, corpus + character pinned. */
    private List<Document> retrieveDocs(
            PreRetrievalPlanner planner, DocumentRetriever retriever, ShakespeareEvalQuestion q) {
        var context = new HashMap<String, Object>();
        context.put(RoutingKeys.CTX_TOP_K, TOP_K);
        context.put(CorpusKeys.CTX_CORPUS, CorpusIds.DRAMA); // R11: concrete corpus, router skipped
        // The character metadata filter — the milestone's headline feature and the real drama
        // workflow (UI: pick corpus + speaker). Decisive for recall: semantic-only retrieval over
        // archaic verse is ~13%@8, but filtering to the speaker's speeches lifts it to ~79%@8.
        if (q.character() != null) {
            context.put(
                    CorpusKeys.CTX_FILTER,
                    new FilterSpec(List.of(q.character()), null, null, null));
        }
        // app.rag.similarity-threshold (0.5) is set in application.yml and outranks a boot
        // default-property, so seed the floor to 0 here: this eval measures grounding, not the
        // precision floor, and bge-m3 drama scores sit below the OpenAI-calibrated 0.5.
        context.put(RoutingKeys.CTX_MIN_SCORE, 0.0);
        var query = Query.builder().text(q.question()).context(context).build();
        query.context().putAll(planner.plan(query));
        var docs = retriever.retrieve(query);
        if (docs.isEmpty()) {
            // Loud, not silent: empty drama retrieval means a wrong collection/profile/corpus, not
            // a
            // hard question — without this the RAG arm just scores 0 and looks like RAG "lost".
            log.warn(
                    "RAG retrieval returned NO drama passages for q='{}' — check the drama collection"
                            + " / profile / corpus pin",
                    q.question());
        }
        return docs;
    }

    /** Render retrieved passages, each labeled with its play / FTLN / speaker, for the prompt. */
    private static String contextBlock(List<Document> docs) {
        var sb = new StringBuilder("Passages from the Folger Shakespeare corpus:\n");
        for (var d : docs) {
            sb.append("- [play=")
                    .append(d.getMetadata().get("play"))
                    .append(" | FTLN=")
                    .append(d.getMetadata().get("ftln_start"))
                    .append(" | speaker=")
                    .append(d.getMetadata().get("character"))
                    .append("] ")
                    .append(d.getText())
                    .append('\n');
        }
        return sb.toString();
    }

    /**
     * Whether a retrieved doc is the golden speech (matching play + speech-head {@code
     * ftln_start}).
     */
    private static boolean isGoldenDoc(Document d, ShakespeareEvalQuestion q) {
        var fs = d.getMetadata().get("ftln_start");
        var pl = d.getMetadata().get("play");
        if (fs == null
                || pl == null
                || !FtlnIndex.norm(pl.toString()).equals(FtlnIndex.norm(q.play()))) {
            return false;
        }
        try {
            return Integer.parseInt(fs.toString().trim()) == q.goldenFtln();
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private ShakespeareArmResult aggregate(Arm arm, int questionCount, List<Sample> samples) {
        int answered = (int) samples.stream().filter(Sample::answered).count();
        double meanIn = samples.stream().mapToInt(Sample::inTok).average().orElse(0.0);
        double meanOut = samples.stream().mapToInt(Sample::outTok).average().orElse(0.0);
        double meanLatency = samples.stream().mapToLong(Sample::latencyMs).average().orElse(0.0);
        double recall = arm.rag() ? rate(samples, Sample::goldenRetrieved) : Double.NaN;
        double usd = (meanIn * arm.inPrice() + meanOut * arm.outPrice()) / 1_000_000.0;
        return new ShakespeareArmResult(
                arm.label(),
                arm.model(),
                arm.rag(),
                questionCount,
                answered,
                rate(samples, Sample::quoteReal),
                rate(samples, Sample::accurate),
                rate(samples, Sample::golden),
                recall,
                meanLatency,
                meanIn,
                meanOut,
                arm.inPrice(),
                arm.outPrice(),
                usd);
    }

    /** Share of attempted samples (a null probe is dropped; a non-answer counts as a miss). */
    private static double rate(List<Sample> samples, Predicate<Sample> flag) {
        return samples.isEmpty()
                ? 0.0
                : (double) samples.stream().filter(flag).count() / samples.size();
    }

    private record Sample(
            boolean answered,
            boolean accurate,
            boolean golden,
            boolean quoteReal,
            boolean goldenRetrieved,
            long latencyMs,
            int inTok,
            int outTok) {}

    /**
     * Parse the model's JSON into {@link EvalAnswer}; a malformed reply → {@code null} (a miss).
     */
    private @Nullable EvalAnswer safeConvert(String text) {
        var direct = tryConvert(text);
        if (direct != null) {
            return direct;
        }
        // The newest models (Sonnet 5 / Fable 5) narrate around the JSON envelope by default —
        // same recovery as the production LlmAnswerParser: retry against the embedded {…} object
        // (first brace to last) before counting the probe as unanswered. Without this, the
        // 2026-07-07 run scored fable-rag 17/38 answered with 17/17 correct — a parse artifact
        // masquerading as a capability result.
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        EvalAnswer recovered =
                start >= 0 && end > start ? tryConvert(text.substring(start, end + 1)) : null;
        if (recovered == null) {
            log.warn("could not parse structured answer: {}", text.replaceAll("\\s+", " "));
        }
        return recovered;
    }

    private @Nullable EvalAnswer tryConvert(String text) {
        try {
            return CONVERTER.convert(text);
        } catch (RuntimeException _) {
            return null;
        }
    }

    private static int orZero(@Nullable Integer v) {
        return v == null ? 0 : v;
    }

    /**
     * Fail before the boot if the answer key is missing — else every arm 401s and wastes a minute.
     */
    private static void requireAnthropicKey() {
        var key = System.getenv("ANTHROPIC_API_KEY");
        if (key == null || key.isBlank() || "placeholder".equals(key)) {
            throw new IllegalStateException(
                    "ANTHROPIC_API_KEY is not set — export it before the eval (every arm would 401):"
                            + " export ANTHROPIC_API_KEY=$(grep '^ANTHROPIC_API_KEY=' .env | cut -d= -f2-)");
        }
    }

    private static Path experimentsDir(Path yaml) {
        // yaml = .../docs/eval/shakespeare.yaml → .../docs → .../docs/experiments
        return yaml.getParent().getParent().resolve("experiments");
    }

    /**
     * Extra properties are passed as COMMAND-LINE ARGS, not {@code .properties()}: the latter is
     * lowest-precedence defaultProperties, which application.yml OUTRANKS — a key the yml defines
     * (e.g. {@code app.rag.hybrid.corpora: []}) silently wins and the "override" never binds (the
     * same trap as the Day-12 minScore bug; first caught here when the hybrid recall pass came back
     * byte-identical to dense).
     */
    private static ConfigurableApplicationContext boot(String... extraProperties) {
        var args = new ArrayList<String>();
        for (var property : extraProperties) {
            args.add("--" + property);
        }
        return new SpringApplicationBuilder(DevRagApplication.class)
                // `local` → Ollama bge-m3 (1024d), matching the ingested devrag_drama_1024.
                .profiles("local")
                .properties(
                        "spring.main.web-application-type=none",
                        // Deterministic single-hop top-K retrieval; corpus is pinned, not routed.
                        "app.rag.router.enabled=false",
                        "app.rag.multihop.enabled=false",
                        "app.rag.corpus-router.enabled=false",
                        // bge-m3 score range — the prod 0.5 floor (OpenAI-calibrated) near-empties
                        // retrieval; the eval measures grounding, not the precision floor. (Hybrid
                        // retrieval ignores the floor by design — RRF scores aren't cosine.)
                        "app.rag.similarity-threshold=0")
                .run(args.toArray(String[]::new));
    }

    /**
     * Boots with hybrid serving flipped on for drama AND asserts the property actually bound —
     * identical dense/hybrid numbers from a silently-unbound override must fail loudly, not read as
     * "hybrid didn't help".
     */
    private static ConfigurableApplicationContext bootHybrid() {
        var ctx = boot("app.rag.hybrid.corpora=drama");
        var bound = ctx.getEnvironment().getProperty("app.rag.hybrid.corpora");
        if (!"drama".equals(bound)) {
            ctx.close();
            throw new IllegalStateException(
                    "app.rag.hybrid.corpora did not bind (got '"
                            + bound
                            + "') — the hybrid pass would silently measure dense retrieval.");
        }
        return ctx;
    }
}
