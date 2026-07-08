package com.devrag.agent.internal.answer;

import com.devrag.agent.CorpusKeys;
import com.devrag.agent.RoutingKeys;
import com.devrag.agent.internal.routing.FilterExtractor;
import com.devrag.agent.internal.routing.PreRetrievalClassificationAdvisor;
import com.devrag.agent.internal.routing.QueryContextualizer;
import com.devrag.common.CorpusIds;
import com.devrag.common.QueryRequest;
import com.devrag.retrieval.FilterSpec;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.stereotype.Component;

/**
 * Builds the prompt + advisor wiring shared by the sync and streaming answer paths (they differ
 * only in {@code systemPromptText}). An explicit request {@code topK} / {@code minScore} is
 * pre-written to the advisor context so the classifier honours the override. The {@code
 * MessageChatMemoryAdvisor} is added <em>only</em> when a non-blank {@code sessionId} is present —
 * the advisor requires a non-null {@code CONVERSATION_ID}, so a session-less request (or any MCP
 * call) must run without it. Advisor order ({@code classify -100 → memory -50 → RAA 0}) is set by
 * {@code getOrder()}, not insertion.
 */
@Component
public class RagPromptBuilder {

    private final RetrievalAugmentationAdvisor ragAdvisor;
    private final PreRetrievalClassificationAdvisor classificationAdvisor;
    private final MessageChatMemoryAdvisor memoryAdvisor;
    private final QueryContextualizer contextualizer;
    private final FilterExtractor filterExtractor;

    public RagPromptBuilder(
            RetrievalAugmentationAdvisor ragAdvisor,
            PreRetrievalClassificationAdvisor classificationAdvisor,
            MessageChatMemoryAdvisor memoryAdvisor,
            QueryContextualizer contextualizer,
            FilterExtractor filterExtractor) {
        this.ragAdvisor = ragAdvisor;
        this.classificationAdvisor = classificationAdvisor;
        this.memoryAdvisor = memoryAdvisor;
        this.contextualizer = contextualizer;
        this.filterExtractor = filterExtractor;
    }

    /**
     * The advisor-wired prompt spec plus two "interpreted" signals surfaced to the client (sync
     * path on {@code ResponseMetadata}, streaming path as SSE events): {@code interpretedQuery} —
     * the standalone query a follow-up was condensed to (null when nothing was rewritten) — and
     * {@code inferredFilter} — a display label for a drama speaker/act/scene filter inferred from
     * the query (null when none was inferred or the caller supplied an explicit filter).
     */
    public record BuiltPrompt(
            ChatClient.ChatClientRequestSpec spec,
            @Nullable String interpretedQuery,
            @Nullable String inferredFilter) {}

    public BuiltPrompt build(QueryRequest request, ChatClient client, String systemPromptText) {
        // Condense follow-ups to a standalone query so the classifier and both retrieval paths run
        // on the resolved question (no-op on the first turn / session-less / MCP calls). When the
        // query WAS rewritten, the standalone form rides the context as CTX_RETRIEVAL_QUERY and the
        // prompt's user message stays the VERBATIM follow-up — so the memory advisor stores what
        // the
        // user actually typed (verbatim-memory decouple), while retrieval/classification still
        // resolve
        // "them".
        var userQuery = contextualizer.contextualize(request.query(), request.sessionId());
        String interpretedQuery = userQuery.equals(request.query()) ? null : userQuery;

        // Infer the drama speaker/act/scene from the (contextualized) query when the drama corpus
        // is
        // pinned and the caller didn't supply an explicit filter — replaces the manual dropdown,
        // and
        // being per-turn it can't carry a stale filter into a follow-up (ADR-017 D12.3).
        var filter = effectiveFilter(request, userQuery);
        var inferredFilter = inferredFilterLabel(request, filter);

        var requestSpec =
                client.prompt()
                        .advisors(
                                spec -> configureAdvisors(spec, request, interpretedQuery, filter))
                        .system(systemPromptText)
                        // Positional contract: the current question is set LAST. At runtime the
                        // memory advisor (order -50) prepends conversation history BEFORE this
                        // message, and RAA (order 0) augments the LAST user message with retrieved
                        // context. If the message ordering ever changes so this is no longer last,
                        // RAA would augment the wrong one. Verbatim (not the rewrite) so memory and
                        // the replayed transcript show what the user typed.
                        .user(request.query());
        return new BuiltPrompt(requestSpec, interpretedQuery, inferredFilter);
    }

    /** Explicit request filter wins; else infer from the query when the drama corpus is pinned. */
    private FilterSpec effectiveFilter(QueryRequest request, String userQuery) {
        var explicit = request.filter();
        if (explicit != null) {
            return new FilterSpec(
                    asList(explicit.character()), explicit.act(), explicit.scene(), null);
        }
        return CorpusIds.DRAMA.equalsIgnoreCase(request.corpus())
                ? filterExtractor.extract(userQuery)
                : FilterSpec.none();
    }

    /** A chip label for an INFERRED filter, e.g. "HAMLET" or "MACBETH · Act 2 · Scene 1". */
    private static @Nullable String inferredFilterLabel(QueryRequest request, FilterSpec filter) {
        if (request.filter() != null || filter.isEmpty()) {
            return null; // an explicit filter isn't "interpreted"; empty → no chip
        }
        var parts = new ArrayList<String>();
        if (!filter.characters().isEmpty()) {
            parts.add(String.join(" + ", filter.characters()));
        }
        if (filter.act() != null) {
            parts.add("Act " + filter.act());
        }
        if (filter.scene() != null) {
            parts.add("Scene " + filter.scene());
        }
        return String.join(" · ", parts);
    }

    /** Wrap a nullable single value as a 0- or 1-element list (for the explicit DramaFilter). */
    private static List<String> asList(@Nullable String value) {
        return value == null || value.isBlank() ? List.of() : List.of(value);
    }

    private void configureAdvisors(
            ChatClient.AdvisorSpec spec,
            QueryRequest request,
            @Nullable String interpretedQuery,
            FilterSpec filter) {
        var sessionId = request.sessionId();
        // Inline branch (not a `withMemory` boolean) so NullAway narrows sessionId to non-null for
        // the CONVERSATION_ID param.
        if (sessionId != null && !sessionId.isBlank()) {
            spec.advisors(classificationAdvisor, memoryAdvisor, ragAdvisor);
            spec.param(ChatMemory.CONVERSATION_ID, sessionId);
        } else {
            spec.advisors(classificationAdvisor, ragAdvisor);
        }
        var topK = request.topK();
        if (topK != null) {
            spec.param(RoutingKeys.CTX_TOP_K, topK);
            spec.param(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_EXPLICIT);
        }
        var minScore = request.minScore();
        if (minScore != null) {
            spec.param(RoutingKeys.CTX_MIN_SCORE, minScore);
        }
        // Redirect retrieval/classification to the rewritten query while the user message stays
        // verbatim (item 12); absent when nothing was rewritten.
        if (interpretedQuery != null) {
            spec.param(RoutingKeys.CTX_RETRIEVAL_QUERY, interpretedQuery);
        }
        // A concrete corpus id pins it (the router skips it); "auto" triggers the router in
        // PreRetrievalPlanner; null leaves the key absent → default corpus.
        var corpus = request.corpus();
        if (corpus != null && !corpus.isBlank()) {
            spec.param(CorpusKeys.CTX_CORPUS, corpus);
        }
        if (!filter.isEmpty()) {
            spec.param(CorpusKeys.CTX_FILTER, filter);
        }
    }
}
