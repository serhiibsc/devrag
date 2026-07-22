package com.devrag.eval;

import com.devrag.agent.CorpusKeys;
import com.devrag.agent.RoutingKeys;
import com.devrag.agent.internal.routing.PreRetrievalPlanner;
import com.devrag.common.CorpusIds;
import com.devrag.retrieval.FilterSpec;
import com.devrag.retrieval.RetrievalService;
import com.devrag.retrieval.RetrievedChunk;
import com.devrag.testsupport.EvalTestSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.client.OpenAIClient;
import com.openai.client.OpenAIClientAsync;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.client.okhttp.OpenAIOkHttpClientAsync;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.document.Document;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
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
 *   <li><b>opus-no-rag / fable-no-rag / gpt-no-rag / deepseek-no-rag</b> — bigger (and cheaper)
 *       models from memory: does scale make FTLNs memorizable? (Pre-empts the "weak baseline"
 *       objection — the memory column should stay ~0% across the whole price range.) {@code
 *       gpt-no-rag} (gpt-5.6-terra) and {@code deepseek-no-rag} make that cross-vendor: fabricated
 *       citations aren't Anthropic-specific.
 *   <li><b>haiku-rag</b> — cheap model + retrieved drama context: cites a real FTLN whose speech
 *       contains the quote → high accuracy, lower cost. <b>The headline.</b>
 *   <li><b>opus-rag</b> — frontier + RAG: does a bigger answer model lift correctness?
 *   <li><b>fable-rag</b> — Anthropic's most capable model (Claude Fable 5) + RAG, the ceiling.
 *       Priced at 2× Opus; thinking is always on (never send a thinking or temperature parameter —
 *       the local profile already omits both, and a generous {@code max_tokens} keeps the always-on
 *       thinking from truncating the JSON answer).
 *   <li><b>deepseek-rag / deepseek-pro-rag</b> — cross-vendor RAG, the first test of the thesis
 *       outside Anthropic's family (the other rag arms are all Anthropic, so "recall bounds
 *       correctness" is otherwise a single-vendor result). Read them on <b>citation-acc</b>:
 *       cited-golden is capped by retrieval recall, which opus/fable already saturate, so grounding
 *       fidelity is the only axis with headroom left.
 * </ol>
 *
 * <p>One context boot; the answer model is overridden <em>per call</em> via {@link ChatOptions}
 * (Anthropic, or a directly-built OpenAI client for the cross-vendor arm) so the Haiku helpers
 * (classifier/router) stay on their configured model. RAG arms retrieve through the production
 * planner→retriever with {@code corpus=drama} pinned and the {@code character} metadata filter
 * applied — the real UI workflow, and decisive for recall: semantic-only retrieval over archaic
 * verse is ~13%@8, the filter lifts it to ~79%@8 (see {@link #retrievalRecallDiagnostic()}). The
 * similarity floor is dropped to 0 (the prod 0.5 is OpenAI-calibrated; bge-m3 drama scores sit
 * below it).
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

    // Per-call answer-token headroom. Fable/Sonnet thinking is always on and shares this budget
    // with
    // the JSON answer; OpenAI reasoning models (gpt-5.6) likewise. Keep it well above the tiny
    // EvalAnswer so a long thinking/reasoning pass can't truncate the object (unbalanced braces →
    // safeConvert's recovery fails → a false "unanswered"). Unused tokens are not billed.
    private static final int ANSWER_MAX_TOKENS = 8192;
    private static final String CORPUS_REF =
            "Folger Shakespeare — 7 plays (`data/folger`), `devrag_drama_1024` (bge-m3, local Ollama)."
                    + " RAG arms retrieve corpus=drama with the `character` metadata filter (the real"
                    + " UI workflow); semantic-only recall@8 is ~13%, the filter lifts it to ~79%";

    /** Appended to the corpus line when the run retrieved hybrid ({@code -Deval.hybrid=true}). */
    private static final String HYBRID_REF_SUFFIX =
            ". HYBRID run: retrieval from `devrag_drama_1024_h` (dense + BM25 sparse, server-side"
                    + " RRF, no cosine floor — ADR-017 D3)";

    /**
     * Which vendor SDK/endpoint an arm's model id routes to, and the config needed to reach it.
     * Everything vendor-specific is data here, so adding a vendor is one entry rather than a new
     * branch at each call site.
     *
     * <p>{@code envVar}/{@code baseUrl} are null for Anthropic (its client comes from the booted
     * context, not a directly-built one). A null {@code baseUrl} on an OpenAI-wire vendor means the
     * SDK default endpoint. {@code capsWithMaxCompletionTokens} is the wire dialect: OpenAI's
     * reasoning models require {@code max_completion_tokens}, while DeepSeek's OpenAI-compatible
     * endpoint accepts only {@code max_tokens}.
     */
    private enum Provider {
        ANTHROPIC(null, null, false),
        OPENAI("OPENAI_API_KEY", null, true),
        DEEPSEEK("DEEPSEEK_API_KEY", "https://api.deepseek.com", false);

        private final @Nullable String envVar;
        private final @Nullable String baseUrl;
        private final boolean capsWithMaxCompletionTokens;

        Provider(
                @Nullable String envVar,
                @Nullable String baseUrl,
                boolean capsWithMaxCompletionTokens) {
            this.envVar = envVar;
            this.baseUrl = baseUrl;
            this.capsWithMaxCompletionTokens = capsWithMaxCompletionTokens;
        }

        /** Vendors reached through the OpenAI wire format (and so the OpenAI SDK client). */
        boolean isOpenAiWire() {
            return this != ANTHROPIC;
        }

        @Nullable String envVar() {
            return envVar;
        }

        @Nullable String baseUrl() {
            return baseUrl;
        }

        boolean capsWithMaxCompletionTokens() {
            return capsWithMaxCompletionTokens;
        }
    }

    /**
     * model = answer model id; in/out = list price USD per 1M tokens (for the cost column).
     * Sources: Anthropic + OpenAI + DeepSeek list pricing as of 2026-07-22 (verified against the
     * published price lists) — deliberately LIST price, not promos: Sonnet 5 has an intro $2/$10
     * discount through 2026-08-31, which would silently drift the cost column when it lapses.
     * DeepSeek prices are the cache-MISS input rate (its cache-hit rate is ~50× lower, so quoting
     * the hit rate would flatter the arm on a set where every question is distinct). {@code
     * provider} selects the vendor (default Anthropic).
     *
     * <p><b>Order is load-bearing:</b> {@code ShakespeareResultsWriter} picks the report's headline
     * arms positionally — the first {@code rag=false} and the first {@code rag=true} entry. New
     * arms are appended within their group so the established {@code haiku-rag} vs {@code
     * sonnet-no-rag} headline survives.
     */
    private record Arm(
            String label,
            String model,
            boolean rag,
            double inPrice,
            double outPrice,
            Provider provider) {
        Arm(String label, String model, boolean rag, double inPrice, double outPrice) {
            this(label, model, rag, inPrice, outPrice, Provider.ANTHROPIC);
        }
    }

    private static final List<Arm> ARMS =
            List.of(
                    new Arm("sonnet-no-rag", "claude-sonnet-5", false, 3.0, 15.0),
                    new Arm("opus-no-rag", "claude-opus-4-8", false, 5.0, 25.0),
                    new Arm("fable-no-rag", "claude-fable-5", false, 10.0, 50.0),
                    // Cross-vendor memory baseline: a frontier OpenAI model (gpt-5.6-terra) from
                    // memory — proves the fabricated-citation result isn't Anthropic-specific (no
                    // GPT
                    // tier has FTLNs memorized, so terra fabricates them exactly as sol would, at
                    // far
                    // less latency/cost). No RAG.
                    new Arm("gpt-no-rag", "gpt-5.6-terra", false, 2.5, 15.0, Provider.OPENAI),
                    new Arm(
                            "deepseek-no-rag",
                            "deepseek-v4-flash",
                            false,
                            0.14,
                            0.28,
                            Provider.DEEPSEEK),
                    new Arm("haiku-rag", "claude-haiku-4-5", true, 1.0, 5.0),
                    new Arm("opus-rag", "claude-opus-4-8", true, 5.0, 25.0),
                    new Arm("fable-rag", "claude-fable-5", true, 10.0, 50.0),
                    // Cross-vendor RAG: the thesis (recall, not the answer model, bounds
                    // correctness) is otherwise shown only within Anthropic's family. Judge these
                    // on
                    // citation-acc — cited-golden is capped by retrieval recall, which opus/fable
                    // already saturate, so only grounding fidelity has headroom left to move.
                    new Arm(
                            "deepseek-rag",
                            "deepseek-v4-flash",
                            true,
                            0.14,
                            0.28,
                            Provider.DEEPSEEK),
                    new Arm(
                            "deepseek-pro-rag",
                            "deepseek-v4-pro",
                            true,
                            0.435,
                            0.87,
                            Provider.DEEPSEEK));

    /**
     * Arms to run — all of {@link #ARMS}, or the {@code -Deval.arms=label1,label2} subset (e.g. a
     * cheap {@code fable-no-rag,fable-rag} pass to validate Fable before paying for every arm).
     * Unknown labels select nothing, caught by the "no arms completed" guard.
     */
    private static List<Arm> selectedArms() {
        var csv = System.getProperty("eval.arms");
        if (csv == null || csv.isBlank()) {
            return ARMS;
        }
        var wanted = List.of(csv.replaceAll("\\s", "").split(","));
        return ARMS.stream().filter(a -> wanted.contains(a.label())).toList();
    }

    /**
     * The arm's structured answer — forced via {@link BeanOutputConverter}, so no regex parsing.
     */
    public record EvalAnswer(String play, Integer ftln, String quote) {}

    private static final BeanOutputConverter<EvalAnswer> CONVERTER =
            new BeanOutputConverter<>(EvalAnswer.class);

    private static final ObjectMapper CACHE_MAPPER = new ObjectMapper();

    /**
     * One cached raw probe: the model's per-generation texts plus the fields scoring needs but
     * can't re-derive offline (retrieval hit, tokens, latency), keyed by arm label + question
     * index. A live run writes these; {@code -Deval.replay} re-scores from them with no boot and no
     * API calls.
     */
    private record CachedProbe(
            String arm,
            int qIdx,
            List<String> genTexts,
            boolean goldenRetrieved,
            int inTok,
            int outTok,
            long latencyMs) {}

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
        var arms = selectedArms(); // all arms, or the -Deval.arms=<labels> subset
        var dramaDir = ShakespeareGoldenSet.locate("data/folger");
        var yaml = ShakespeareGoldenSet.locate("docs/eval/shakespeare.yaml");
        var index = FtlnIndex.fromDir(dramaDir);
        var questions = ShakespeareGoldenSet.load(yaml);

        // -Deval.hybrid=true → RAG arms retrieve hybrid (dense+BM25, RRF) from devrag_drama_1024_h
        // through the production path — the post-D3 re-run. Default stays dense for comparability.
        boolean hybrid = Boolean.getBoolean("eval.hybrid");
        var corpusRef = hybrid ? CORPUS_REF + HYBRID_REF_SUFFIX : CORPUS_REF;

        // -Deval.replay → re-score the raw responses a prior live run cached: no boot, no API
        // calls,
        // no keys. Valid when you changed parsing/scoring/reporting; a
        // prompt/model/question/retrieval
        // change needs a fresh live run (the cache would be stale).
        if (Boolean.getBoolean("eval.replay")) {
            replayFromCache(yaml, date, corpusRef, arms, questions, index, hybrid);
            return;
        }
        // Any Anthropic arm needs the key for its answer call — and EVERY rag arm needs it too,
        // whatever its vendor, because retrieval runs through the planner's Haiku
        // classify/decompose
        // calls (retrieveDocs → planner.plan). Gating on provider alone let a non-Anthropic rag arm
        // past this check and into 401s deep in the run.
        if (arms.stream().anyMatch(a -> a.provider() == Provider.ANTHROPIC || a.rag())) {
            EvalTestSupport.requireAnthropicKey(); // fail fast, not after a 1-min boot + 50 × 401s
        }

        // -Deval.resume → reuse any already-cached (arm, question) response and call the model ONLY
        // for the gaps (e.g. finish an arm an API-credit cap cut short). Reused responses are
        // carried
        // into the merged cache write, so the arm ends up whole.
        boolean resume = Boolean.getBoolean("eval.resume");
        var prior = resume ? loadCache(cacheFile(yaml, date, hybrid)) : List.<CachedProbe>of();

        var cache = new ArrayList<CachedProbe>();
        var results = new ArrayList<ShakespeareArmResult>();
        try (ConfigurableApplicationContext ctx = hybrid ? bootHybrid() : boot()) {
            var chatClient = ctx.getBean(ChatClient.class);
            // Cross-vendor clients are built directly (spring.ai.model.chat=anthropic backs off
            // OpenAI's chat auto-config), and only for the providers a selected arm actually needs.
            // A provider whose key is absent maps to null → its live calls are skipped (cached ones
            // still replay), so one missing key never fails the other vendors' arms.
            var vendorClients = new EnumMap<Provider, ChatClient>(Provider.class);
            arms.stream()
                    .map(Arm::provider)
                    .filter(Provider::isOpenAiWire)
                    .distinct()
                    .forEach(
                            p -> {
                                // Absent key → leave the provider out; get() then yields null and
                                // the arm is skipped, so the map's value type stays non-null.
                                var client = buildOpenAiWireClient(p);
                                if (client != null) {
                                    vendorClients.put(p, client);
                                }
                            });
            var planner = ctx.getBean(PreRetrievalPlanner.class);
            var retriever = ctx.getBean(DocumentRetriever.class);

            for (var arm : arms) {
                var armClient =
                        arm.provider().isOpenAiWire()
                                ? vendorClients.get(arm.provider())
                                : chatClient;
                if (armClient == null && !resume) {
                    log.warn("skipping arm {} — {} not set", arm.label(), arm.provider().envVar());
                    continue;
                }
                log.info("running arm {} (model={}, rag={})", arm.label(), arm.model(), arm.rag());
                var samples = new ArrayList<Sample>();
                for (int qi = 0; qi < questions.size(); qi++) {
                    var q = questions.get(qi);
                    var hit = resume ? findCached(prior, arm.label(), qi) : null;
                    Sample s;
                    if (hit != null) {
                        cache.add(hit); // carry the reused response into the merged write
                        s =
                                score(
                                        arm.label(),
                                        hit.genTexts(),
                                        hit.goldenRetrieved(),
                                        hit.inTok(),
                                        hit.outTok(),
                                        hit.latencyMs(),
                                        q,
                                        index);
                    } else if (armClient == null) {
                        continue; // an OpenAI gap we have no key to fill — leave it out
                    } else {
                        s = probe(arm, armClient, planner, retriever, index, q, qi, cache);
                    }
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
        writeCache(cacheFile(yaml, date, hybrid), cache);

        if (results.isEmpty()) {
            throw new IllegalStateException("No arms completed (check infra / API credits above).");
        }
        var written =
                ShakespeareResultsWriter.write(
                        EvalTestSupport.experimentsDir(), date, corpusRef, results);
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
     * One question through one arm (LIVE): call the model, cache the raw response, then {@link
     * #score} it. Caching the raw generation texts lets {@code -Deval.replay} re-score offline.
     */
    private @Nullable Sample probe(
            Arm arm,
            ChatClient chatClient,
            PreRetrievalPlanner planner,
            DocumentRetriever retriever,
            FtlnIndex index,
            ShakespeareEvalQuestion q,
            int qIdx,
            List<CachedProbe> cache) {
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
                            .options(optionsFor(arm))
                            .system(system)
                            .user(user)
                            .call()
                            .chatResponse();
            long latencyMs = (System.nanoTime() - start) / 1_000_000;
            List<String> genTexts = response == null ? List.of() : generationTexts(response);
            var usage = response == null ? null : response.getMetadata().getUsage();
            int inTok = usage == null ? 0 : orZero(usage.getPromptTokens());
            int outTok = usage == null ? 0 : orZero(usage.getCompletionTokens());

            cache.add(
                    new CachedProbe(
                            arm.label(),
                            qIdx,
                            genTexts,
                            goldenRetrieved,
                            inTok,
                            outTok,
                            latencyMs));
            return score(
                    arm.label(), genTexts, goldenRetrieved, inTok, outTok, latencyMs, q, index);
        } catch (RuntimeException e) {
            log.warn("probe failed arm={} q='{}': {}", arm.label(), q.question(), e.getMessage());
            return null;
        }
    }

    /**
     * Score one probe's raw generation texts against the FtlnIndex ground truth — the single
     * scoring path shared by the live run and {@code -Deval.replay}, so the two can never diverge.
     */
    private Sample score(
            String armLabel,
            List<String> genTexts,
            boolean goldenRetrieved,
            int inTok,
            int outTok,
            long latencyMs,
            ShakespeareEvalQuestion q,
            FtlnIndex index) {
        String text = String.join("\n", genTexts);
        var ans = safeConvert(text);
        String play = ans == null ? null : ans.play();
        Integer ftln = ans == null ? null : ans.ftln();
        String quote = ans == null ? null : ans.quote();

        boolean answered = ftln != null && quote != null && !quote.isBlank();
        // Use the model's stated play when present, else the question's golden play (the question
        // already names it) — fair to both arms.
        String citedPlay = play != null && !play.isBlank() ? play : q.play();
        boolean accurate = ShakespeareMetrics.citationAccurate(citedPlay, ftln, quote, index);
        boolean golden = ShakespeareMetrics.citedGolden(ftln, q.goldenFtln());
        // quote-real is play-scoped to the question's play: a real line, cite or not.
        boolean quoteReal = ShakespeareMetrics.quoteReal(q.play(), quote, index);

        log.info(
                "arm={} play={} ftln={} acc={} golden={} qReal={} recalled={} ms={} in={} out={}"
                        + " q='{}'",
                armLabel,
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
        log.debug("arm={} raw={}", armLabel, text.replaceAll("\\s+", " "));
        return new Sample(
                answered, accurate, golden, quoteReal, goldenRetrieved, latencyMs, inTok, outTok);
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
     * The non-blank text of EVERY generation, not just {@code getResult()}. Spring AI's Anthropic
     * mapping emits one {@link org.springframework.ai.chat.model.Generation} per content block, and
     * with extended thinking (always on for Fable 5) the thinking block comes first — so {@code
     * getResult().getOutput().getText()} is the empty thinking block while the JSON lives in a
     * later generation. Scoring joins these; {@link #safeConvert} then strips any leading prose.
     */
    private static List<String> generationTexts(ChatResponse response) {
        return response.getResults().stream()
                .map(g -> g.getOutput().getText())
                .filter(t -> t != null && !t.isBlank())
                .toList();
    }

    /**
     * Parse the model's JSON into {@link EvalAnswer}; a malformed reply → {@code null} (a miss).
     */
    private @Nullable EvalAnswer safeConvert(String text) {
        // Empty content (e.g. a `refusal` stop reason) is an honest miss, not a parse failure.
        if (text == null || text.isBlank()) {
            return null;
        }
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
     * Per-call model + token options, by provider. Only the model and a generous answer-token cap
     * are set — never temperature or a thinking parameter: Fable/Opus 4.8 reject {@code
     * temperature}, Fable's thinking is always on (the local profile omits both), and gpt-5.6
     * reasoning models reject {@code temperature} and use {@code max_completion_tokens} instead of
     * {@code max_tokens}.
     */
    private static ChatOptions.Builder<?> optionsFor(Arm arm) {
        if (!arm.provider().isOpenAiWire()) {
            return AnthropicChatOptions.builder().model(arm.model()).maxTokens(ANSWER_MAX_TOKENS);
        }
        var openAi = OpenAiChatOptions.builder().model(arm.model());
        // Same options class, different wire dialect: gpt-5.6 reasoning models require
        // max_completion_tokens, while DeepSeek's OpenAI-compatible endpoint accepts only
        // max_tokens (sending the wrong one is rejected, not silently ignored).
        return arm.provider().capsWithMaxCompletionTokens()
                ? openAi.maxCompletionTokens(ANSWER_MAX_TOKENS)
                : openAi.maxTokens(ANSWER_MAX_TOKENS);
    }

    /**
     * ChatClient for a cross-vendor arm, built directly from the official OpenAI SDK client (Spring
     * AI's OpenAI chat auto-config is off under {@code spring.ai.model.chat=anthropic}). Any vendor
     * exposing the OpenAI wire format reuses it — only the key and base URL differ. Both sync and
     * async clients are supplied so {@code OpenAiChatModel.build()} never falls back to an unkeyed
     * client. Returns {@code null} when the key is absent so the arm is skipped, not failed.
     */
    private static @Nullable ChatClient buildOpenAiWireClient(Provider provider) {
        var envVar = provider.envVar();
        var key = envVar == null ? null : System.getenv(envVar);
        if (key == null || key.isBlank() || "placeholder".equals(key)) {
            return null;
        }
        var sync = OpenAIOkHttpClient.builder().apiKey(key);
        var async = OpenAIOkHttpClientAsync.builder().apiKey(key);
        var baseUrl = provider.baseUrl();
        if (baseUrl != null) {
            sync.baseUrl(baseUrl);
            async.baseUrl(baseUrl);
        }
        OpenAIClient syncClient = sync.build();
        OpenAIClientAsync asyncClient = async.build();
        var model =
                OpenAiChatModel.builder()
                        .openAiClient(syncClient)
                        .openAiClientAsync(asyncClient)
                        .build();
        return ChatClient.create(model);
    }

    /**
     * Raw-response cache path (gitignored, survives {@code gradle clean}); one file per run mode.
     */
    private static Path cacheFile(Path yaml, String date, boolean hybrid) {
        // yaml = .../docs/eval/shakespeare.yaml → repo root (docs/eval → docs → root)
        Path repo = yaml.getParent().getParent().getParent();
        return repo.resolve(".eval-cache")
                .resolve("shakespeare-" + date + (hybrid ? "-hybrid" : "") + ".jsonl");
    }

    /**
     * Persist the run's raw responses as JSONL for {@code -Deval.replay}, MERGING with any existing
     * cache: entries for arms in this run replace their old versions; arms not in this run are
     * kept. So partial runs accumulate — cache the expensive Fable arms once, later run only the
     * cheap arms, then replay the whole table without re-paying for Fable.
     */
    private void writeCache(Path file, List<CachedProbe> fresh) {
        try {
            var freshArms = new HashSet<String>();
            for (var c : fresh) {
                freshArms.add(c.arm());
            }
            var merged = new ArrayList<CachedProbe>();
            if (Files.exists(file)) {
                for (var line : Files.readAllLines(file)) {
                    if (!line.isBlank()) {
                        var c = CACHE_MAPPER.readValue(line, CachedProbe.class);
                        if (!freshArms.contains(c.arm())) {
                            merged.add(c); // keep arms not re-run this time
                        }
                    }
                }
            }
            merged.addAll(fresh);
            Files.createDirectories(file.getParent());
            var lines = new ArrayList<String>(merged.size());
            for (var c : merged) {
                lines.add(CACHE_MAPPER.writeValueAsString(c));
            }
            Files.write(file, lines);
            log.info(
                    "cached {} responses across {} arms → {} (re-score with -Deval.replay=true)",
                    merged.size(),
                    merged.stream().map(CachedProbe::arm).distinct().count(),
                    file);
        } catch (IOException e) {
            log.warn("could not write eval cache {}: {}", file, e.getMessage());
        }
    }

    /** Read the JSONL cache (empty list if absent or unreadable). */
    private List<CachedProbe> loadCache(Path file) {
        var out = new ArrayList<CachedProbe>();
        try {
            if (Files.exists(file)) {
                for (var line : Files.readAllLines(file)) {
                    if (!line.isBlank()) {
                        out.add(CACHE_MAPPER.readValue(line, CachedProbe.class));
                    }
                }
            }
        } catch (IOException e) {
            log.warn("could not read eval cache {}: {}", file, e.getMessage());
        }
        return out;
    }

    private static @Nullable CachedProbe findCached(List<CachedProbe> cache, String arm, int qIdx) {
        for (var c : cache) {
            if (c.qIdx() == qIdx && c.arm().equals(arm)) {
                return c;
            }
        }
        return null;
    }

    /**
     * Re-score the cached raw responses into the same report a live run would write — no boot, no
     * API calls, no keys. Only the selected arms present in the cache are emitted.
     */
    private void replayFromCache(
            Path yaml,
            String date,
            String corpusRef,
            List<Arm> arms,
            List<ShakespeareEvalQuestion> questions,
            FtlnIndex index,
            boolean hybrid) {
        var file = cacheFile(yaml, date, hybrid);
        var cached = loadCache(file);
        if (cached.isEmpty()) {
            throw new IllegalStateException(
                    "replay: no cached responses at " + file + " — do a live run first");
        }
        var results = new ArrayList<ShakespeareArmResult>();
        for (var arm : arms) {
            var samples =
                    cached.stream()
                            .filter(c -> c.arm().equals(arm.label()))
                            .map(
                                    c ->
                                            score(
                                                    arm.label(),
                                                    c.genTexts(),
                                                    c.goldenRetrieved(),
                                                    c.inTok(),
                                                    c.outTok(),
                                                    c.latencyMs(),
                                                    questions.get(c.qIdx()),
                                                    index))
                            .toList();
            if (!samples.isEmpty()) {
                results.add(aggregate(arm, questions.size(), samples));
            }
        }
        if (results.isEmpty()) {
            throw new IllegalStateException(
                    "replay: no cached responses for the selected arms in " + file);
        }
        var written =
                ShakespeareResultsWriter.write(
                        EvalTestSupport.experimentsDir(), date, corpusRef, results);
        log.info("shakespeare eval REPLAYED from cache → {} ({} arms)", written, results.size());
    }

    /**
     * Extra properties are passed as COMMAND-LINE ARGS, not {@code .properties()}: the latter is
     * lowest-precedence defaultProperties, which application.yml OUTRANKS — a key the yml defines
     * (e.g. {@code app.rag.hybrid.corpora: []}) silently wins and the "override" never binds (the
     * same trap as the Day-12 minScore bug; first caught here when the hybrid recall pass came back
     * byte-identical to dense).
     */
    private static ConfigurableApplicationContext boot(String... extraProperties) {
        // `local` → Ollama bge-m3 (1024d), matching the ingested devrag_drama_1024. Deterministic
        // single-hop top-K retrieval; corpus is pinned, not routed.
        return EvalTestSupport.bootEval(
                List.of("local"),
                Map.of(
                        "app.rag.router.enabled", "false",
                        "app.rag.multihop.enabled", "false",
                        "app.rag.corpus-router.enabled", "false"),
                extraProperties);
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
