package com.devrag.agent.internal.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.devrag.agent.CorpusKeys;
import com.devrag.agent.MultihopKeys;
import com.devrag.agent.RoutingKeys;
import com.devrag.agent.internal.MultihopProperties;
import com.devrag.agent.internal.SubQueryPlan;
import com.devrag.agent.internal.routing.RoutingDecision.Label;
import com.devrag.common.CorpusIds;
import com.devrag.retrieval.FilterSpec;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * Isolated tests for the pre-retrieval classification advisor — no Spring context, no chain
 * invocation. We call {@code before(...)} directly and assert what the advisor wrote into the
 * request's context. The chain is a never-called mock.
 *
 * <p>The {@code multihopExecutor} is a same-thread executor ({@code Runnable::run}) so the two
 * parallel classify/decompose tasks run synchronously on the test thread — deterministic, and MDC
 * (written on the calling thread in {@code writeRouting}/{@code writeMultihop}) remains observable.
 */
class PreRetrievalClassificationAdvisorTest {

    private static final int BROAD_TOP_K = 10;
    private static final int SPECIFIC_TOP_K = 3;

    private final QueryClassifier classifier = mock(QueryClassifier.class);
    private final QueryDecomposer decomposer = mock(QueryDecomposer.class);
    private final CorpusRouter corpusRouter = mock(CorpusRouter.class);
    private final FilterExtractor filterExtractor = mock(FilterExtractor.class);
    private final AdvisorChain chain = mock(AdvisorChain.class);
    // Same-thread executor: supplyAsync runs the supplier inline.
    private final ExecutorService sameThread = new SameThreadExecutorService();

    // Auto mode fires the (speculative) filter extractor; default to "no filter" so tests that
    // don't
    // care about the drama filter aren't forced to stub it (per-test stubs override this).
    @BeforeEach
    void defaultNoFilter() {
        when(filterExtractor.extract(anyString())).thenReturn(FilterSpec.none());
    }

    private PreRetrievalClassificationAdvisor advisor(
            boolean routerEnabled, boolean multihopEnabled) {
        // Only the `enabled` flag matters here; the other knobs feed the retriever. Decision logic
        // now lives in PreRetrievalPlanner (Step 3a); the advisor delegates to it — this test stays
        // the behavior-preservation guard over the advisor's observable before()/after() output.
        var props = new MultihopProperties(multihopEnabled, 5, 10, 60, 4, 2);
        var routing =
                new RoutingProperties(
                        new RoutingProperties.Router(
                                routerEnabled,
                                new RoutingProperties.TopK(BROAD_TOP_K, SPECIFIC_TOP_K)),
                        new RoutingProperties.CorpusRouter(true));
        var planner =
                new PreRetrievalPlanner(
                        classifier,
                        decomposer,
                        corpusRouter,
                        filterExtractor,
                        sameThread,
                        props,
                        routing);
        return new PreRetrievalClassificationAdvisor(planner);
    }

    private static ChatClientRequest requestWith(String query, Map<String, Object> context) {
        return ChatClientRequest.builder()
                .prompt(new Prompt(new UserMessage(query)))
                .context(context)
                .build();
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void order_isLessThanRaa() {
        assertThat(advisor(true, true).getOrder()).isLessThan(0);
    }

    // --- Routing branches (Day-5 behavior preserved) ---

    @Test
    void broadQuery_writesBroadTopKAndRouterSource() {
        when(classifier.classify(anyString()))
                .thenReturn(new RoutingDecision(Label.BROAD, 0.9, "overview"));
        when(decomposer.decompose(anyString()))
                .thenReturn(new Decomposition(List.of("only one"), "atomic"));

        var out = advisor(true, true).before(requestWith("What is Quarkus?", Map.of()), chain);

        assertThat(out.context())
                .containsEntry(RoutingKeys.CTX_TOP_K, BROAD_TOP_K)
                .containsEntry(RoutingKeys.CTX_LABEL, "BROAD")
                .containsEntry(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_ROUTER);

        assertThat(MDC.get(RoutingKeys.CTX_TOP_K)).isEqualTo(String.valueOf(BROAD_TOP_K));
        assertThat(MDC.get(RoutingKeys.CTX_LABEL)).isEqualTo("BROAD");
        assertThat(MDC.get(RoutingKeys.CTX_SOURCE)).isEqualTo(RoutingKeys.SRC_ROUTER);
    }

    @Test
    void specificQuery_writesSpecificTopKAndRouterSource() {
        when(classifier.classify(anyString()))
                .thenReturn(new RoutingDecision(Label.SPECIFIC, 0.9, "names a property"));
        when(decomposer.decompose(anyString()))
                .thenReturn(new Decomposition(List.of("only one"), "atomic"));

        var out = advisor(true, true).before(requestWith("Set quarkus.http.port", Map.of()), chain);

        assertThat(out.context())
                .containsEntry(RoutingKeys.CTX_TOP_K, SPECIFIC_TOP_K)
                .containsEntry(RoutingKeys.CTX_LABEL, "SPECIFIC")
                .containsEntry(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_ROUTER);
    }

    @Test
    void disabled_skipsClassifyAndStampsDefault() {
        // Router disabled, multihop disabled: neither LLM call fires.
        var out = advisor(false, false).before(requestWith("anything", Map.of()), chain);

        assertThat(out.context())
                .containsEntry(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_DEFAULT)
                .doesNotContainKey(RoutingKeys.CTX_TOP_K)
                .doesNotContainKey(RoutingKeys.CTX_LABEL)
                .containsEntry(MultihopKeys.CTX_ENABLED, false);
        verify(classifier, never()).classify(anyString());
        verify(decomposer, never()).decompose(anyString());
    }

    // --- Explicit-topK branch: decomposer STILL runs, router does NOT ---

    @Test
    void explicitTopK_skipsClassifyButStillDecomposes() {
        Map<String, Object> incoming = Map.of(RoutingKeys.CTX_TOP_K, 7);
        when(decomposer.decompose(anyString()))
                .thenReturn(new Decomposition(List.of("sub a", "sub b"), "compositional"));

        var out = advisor(true, true).before(requestWith("anything", incoming), chain);

        // Router short-circuited.
        assertThat(out.context())
                .containsEntry(RoutingKeys.CTX_TOP_K, 7)
                .containsEntry(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_EXPLICIT);
        verify(classifier, never()).classify(anyString());

        // Decomposer still ran and multi-hop turned on (2 sub-queries).
        verify(decomposer).decompose("anything");
        assertThat(out.context())
                .containsEntry(MultihopKeys.CTX_ENABLED, true)
                .containsEntry(MultihopKeys.CTX_SUB_QUERY_COUNT, 2);
        assertThat(out.context().get(MultihopKeys.CTX_SUB_QUERIES))
                .isEqualTo(List.of("sub a", "sub b"));
    }

    // --- Both-succeed: multi-hop enabled only when >1 sub-query ---

    @Test
    void bothSucceed_multihopEnabledWhenSplit() {
        when(classifier.classify(anyString()))
                .thenReturn(new RoutingDecision(Label.BROAD, 0.9, "overview"));
        when(decomposer.decompose(anyString()))
                .thenReturn(new Decomposition(List.of("q1", "q2", "q3"), "multi-aspect"));

        var out = advisor(true, true).before(requestWith("a compositional query", Map.of()), chain);

        assertThat(out.context())
                .containsEntry(RoutingKeys.CTX_TOP_K, BROAD_TOP_K)
                .containsEntry(MultihopKeys.CTX_ENABLED, true)
                .containsEntry(MultihopKeys.CTX_SUB_QUERY_COUNT, 3);
        assertThat(MDC.get(MultihopKeys.CTX_SUB_QUERY_COUNT)).isEqualTo("3");
    }

    @Test
    void atomicDecomposition_multihopDisabledForRequest() {
        when(classifier.classify(anyString()))
                .thenReturn(new RoutingDecision(Label.SPECIFIC, 0.9, "atomic"));
        when(decomposer.decompose(anyString()))
                .thenReturn(new Decomposition(List.of("just the original"), "atomic"));

        var out = advisor(true, true).before(requestWith("atomic query", Map.of()), chain);

        // Single sub-query → multi-hop off, but the list is still written (retriever bypasses).
        assertThat(out.context())
                .containsEntry(MultihopKeys.CTX_ENABLED, false)
                .containsEntry(MultihopKeys.CTX_SUB_QUERY_COUNT, 1);
    }

    // --- Corpus routing (ADR-017 "auto" mode): only fires on the "auto" sentinel ---

    @Test
    void autoCorpus_invokesRouterAndWritesResolvedCorpus() {
        when(corpusRouter.route(anyString())).thenReturn(CorpusIds.DRAMA);

        var out =
                advisor(false, false)
                        .before(
                                requestWith(
                                        "what does Hamlet say about death?",
                                        Map.of(CorpusKeys.CTX_CORPUS, CorpusIds.AUTO)),
                                chain);

        verify(corpusRouter).route("what does Hamlet say about death?");
        assertThat(out.context()).containsEntry(CorpusKeys.CTX_CORPUS, CorpusIds.DRAMA);
    }

    @Test
    void pinnedCorpus_skipsRouterAndKeepsSelection() {
        var out =
                advisor(false, false)
                        .before(
                                requestWith(
                                        "How do I configure a datasource?",
                                        Map.of(CorpusKeys.CTX_CORPUS, CorpusIds.DRAMA)),
                                chain);

        verify(corpusRouter, never()).route(anyString());
        verify(filterExtractor, never()).extract(anyString());
        assertThat(out.context())
                .containsEntry(CorpusKeys.CTX_CORPUS, CorpusIds.DRAMA)
                .doesNotContainKey(CorpusKeys.CTX_SUB_PLANS);
    }

    // --- Federated per-sub-query retrieval (auto mode) ---

    @Test
    void autoCorpus_atomicDrama_pinsCorpusAndInfersFilter() {
        // Atomic (multi-hop off) auto query that routes to drama: one corpus, its inferred filter.
        when(corpusRouter.route(anyString())).thenReturn(CorpusIds.DRAMA);
        when(filterExtractor.extract(anyString())).thenReturn(dramaFilter("HAMLET"));

        var out =
                advisor(false, false)
                        .before(
                                requestWith(
                                        "what does Hamlet say about death",
                                        Map.of(CorpusKeys.CTX_CORPUS, CorpusIds.AUTO)),
                                chain);

        assertThat(out.context())
                .containsEntry(CorpusKeys.CTX_CORPUS, CorpusIds.DRAMA)
                .containsEntry(CorpusKeys.CTX_FILTER, dramaFilter("HAMLET"))
                .doesNotContainKey(CorpusKeys.CTX_SUB_PLANS);
    }

    @Test
    void autoCorpus_compositional_federatesEachSubQuery() {
        var whole = "enable CORS in Quarkus and Polonius's advice to Laertes";
        when(classifier.classify(anyString()))
                .thenReturn(new RoutingDecision(Label.BROAD, 0.9, "overview"));
        when(corpusRouter.route(whole)).thenReturn(CorpusIds.QUARKUS); // whole-query fallback route
        when(corpusRouter.route("enable CORS in Quarkus")).thenReturn(CorpusIds.QUARKUS);
        when(corpusRouter.route("Polonius's advice to Laertes")).thenReturn(CorpusIds.DRAMA);
        when(decomposer.decompose(anyString()))
                .thenReturn(
                        new Decomposition(
                                List.of("enable CORS in Quarkus", "Polonius's advice to Laertes"),
                                "cross-corpus"));
        when(filterExtractor.extract("Polonius's advice to Laertes"))
                .thenReturn(dramaFilter("POLONIUS"));

        var out =
                advisor(true, true)
                        .before(
                                requestWith(whole, Map.of(CorpusKeys.CTX_CORPUS, CorpusIds.AUTO)),
                                chain);

        // Each sub-query carries its own corpus; only the drama sub carries an inferred filter.
        @SuppressWarnings("unchecked")
        var plans = (List<SubQueryPlan>) out.context().get(CorpusKeys.CTX_SUB_PLANS);
        assertThat(plans)
                .extracting(SubQueryPlan::text)
                .containsExactly("enable CORS in Quarkus", "Polonius's advice to Laertes");
        assertThat(plans)
                .extracting(SubQueryPlan::corpusId)
                .containsExactly(CorpusIds.QUARKUS, CorpusIds.DRAMA);
        assertThat(plans.get(0).filter().isEmpty()).isTrue(); // Quarkus sub: no drama filter
        assertThat(plans.get(1).filter()).isEqualTo(dramaFilter("POLONIUS"));
    }

    private static FilterSpec dramaFilter(String character) {
        return new FilterSpec(List.of(character), null, null, null);
    }

    // --- Fail-safe branches ---

    @Test
    void classifierThrows_failsSafeToSpecificTopK() {
        when(classifier.classify(anyString())).thenThrow(new RuntimeException("haiku down"));
        when(decomposer.decompose(anyString()))
                .thenReturn(new Decomposition(List.of("one"), "atomic"));

        var out = advisor(true, true).before(requestWith("anything", Map.of()), chain);

        // Fail-safe label is SPECIFIC → specific topK.
        assertThat(out.context())
                .containsEntry(RoutingKeys.CTX_TOP_K, SPECIFIC_TOP_K)
                .containsEntry(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_ROUTER);
    }

    @Test
    void decomposerThrows_multihopDisabledForRequest() {
        when(classifier.classify(anyString()))
                .thenReturn(new RoutingDecision(Label.BROAD, 0.9, "overview"));
        when(decomposer.decompose(anyString())).thenThrow(new RuntimeException("haiku down"));

        var out = advisor(true, true).before(requestWith("anything", Map.of()), chain);

        // Router unaffected; multi-hop falls back to the single-query (original) → disabled.
        assertThat(out.context())
                .containsEntry(RoutingKeys.CTX_TOP_K, BROAD_TOP_K)
                .containsEntry(MultihopKeys.CTX_ENABLED, false)
                .containsEntry(MultihopKeys.CTX_SUB_QUERY_COUNT, 1);
    }

    @Test
    void multihopDisabledGlobally_skipsDecomposer() {
        when(classifier.classify(anyString()))
                .thenReturn(new RoutingDecision(Label.BROAD, 0.9, "overview"));

        var out = advisor(true, false).before(requestWith("anything", Map.of()), chain);

        verify(decomposer, never()).decompose(anyString());
        assertThat(out.context())
                .containsEntry(MultihopKeys.CTX_ENABLED, false)
                .doesNotContainKey(MultihopKeys.CTX_SUB_QUERIES);
    }

    // --- Cleanup ---

    @Test
    void after_removesRoutingAndMultihopMdcEntries() {
        MDC.put(RoutingKeys.CTX_TOP_K, "10");
        MDC.put(RoutingKeys.CTX_LABEL, "BROAD");
        MDC.put(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_ROUTER);
        MDC.put(MultihopKeys.CTX_SUB_QUERY_COUNT, "3");

        var passthrough = mock(ChatClientResponse.class);
        var returned = advisor(true, true).after(passthrough, chain);

        assertThat(returned).isSameAs(passthrough);
        assertThat(MDC.get(RoutingKeys.CTX_TOP_K)).isNull();
        assertThat(MDC.get(RoutingKeys.CTX_LABEL)).isNull();
        assertThat(MDC.get(RoutingKeys.CTX_SOURCE)).isNull();
        assertThat(MDC.get(MultihopKeys.CTX_SUB_QUERY_COUNT)).isNull();
    }

    /**
     * Minimal {@link ExecutorService} that runs every task synchronously on the caller's thread.
     */
    private static final class SameThreadExecutorService
            extends java.util.concurrent.AbstractExecutorService {
        @Override
        public void execute(Runnable command) {
            command.run();
        }

        @Override
        public void shutdown() {
            // No-op: nothing to release in a synchronous, caller-thread executor.
        }

        @Override
        public List<Runnable> shutdownNow() {
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return false;
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public boolean awaitTermination(long timeout, java.util.concurrent.TimeUnit unit) {
            return true;
        }
    }
}
