package com.devrag.agent.internal.answer;

import com.devrag.agent.CorpusKeys;
import com.devrag.agent.RoutingKeys;
import com.devrag.agent.internal.routing.PreRetrievalClassificationAdvisor;
import com.devrag.agent.internal.routing.QueryContextualizer;
import com.devrag.common.DramaFilter;
import com.devrag.common.QueryRequest;
import com.devrag.retrieval.FilterSpec;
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

    public RagPromptBuilder(
            RetrievalAugmentationAdvisor ragAdvisor,
            PreRetrievalClassificationAdvisor classificationAdvisor,
            MessageChatMemoryAdvisor memoryAdvisor,
            QueryContextualizer contextualizer) {
        this.ragAdvisor = ragAdvisor;
        this.classificationAdvisor = classificationAdvisor;
        this.memoryAdvisor = memoryAdvisor;
        this.contextualizer = contextualizer;
    }

    /**
     * The advisor-wired prompt spec plus {@code interpretedQuery} — the standalone query the
     * contextualizer rewrote the follow-up to, or {@code null} when nothing was rewritten (first
     * turn, session-less/MCP, disabled, or already standalone). Both answer paths surface it: the
     * sync path on {@code ResponseMetadata}, the streaming path as an {@code interpreted} SSE
     * event.
     */
    public record BuiltPrompt(
            ChatClient.ChatClientRequestSpec spec, @Nullable String interpretedQuery) {}

    public BuiltPrompt build(QueryRequest request, ChatClient client, String systemPromptText) {
        // Condense follow-ups to a standalone query so the classifier and both retrieval paths run
        // on the resolved question (no-op on the first turn / session-less / MCP calls). When the
        // query WAS rewritten, the standalone form rides the context as CTX_RETRIEVAL_QUERY and the
        // prompt's user message stays the VERBATIM follow-up — so the memory advisor stores what
        // the
        // user actually typed (verbatim-memory decouple), while retrieval/classification still resolve
        // "them".
        String userQuery = contextualizer.contextualize(request.query(), request.sessionId());
        String interpretedQuery = userQuery.equals(request.query()) ? null : userQuery;
        var requestSpec =
                client.prompt()
                        .advisors(spec -> configureAdvisors(spec, request, interpretedQuery))
                        .system(systemPromptText)
                        // Positional contract: the current question is set LAST. At runtime the
                        // memory advisor (order -50) prepends conversation history BEFORE this
                        // message, and RAA (order 0) augments the LAST user message with retrieved
                        // context. If the message ordering ever changes so this is no longer last,
                        // RAA would augment the wrong one. Verbatim (not the rewrite) so memory and
                        // the replayed transcript show what the user typed.
                        .user(request.query());
        return new BuiltPrompt(requestSpec, interpretedQuery);
    }

    private void configureAdvisors(
            ChatClient.AdvisorSpec spec, QueryRequest request, @Nullable String interpretedQuery) {
        String sessionId = request.sessionId();
        // Inline branch (not a `withMemory` boolean) so NullAway narrows sessionId to non-null for
        // the CONVERSATION_ID param.
        if (sessionId != null && !sessionId.isBlank()) {
            spec.advisors(classificationAdvisor, memoryAdvisor, ragAdvisor);
            spec.param(ChatMemory.CONVERSATION_ID, sessionId);
        } else {
            spec.advisors(classificationAdvisor, ragAdvisor);
        }
        Integer topK = request.topK();
        if (topK != null) {
            spec.param(RoutingKeys.CTX_TOP_K, topK);
            spec.param(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_EXPLICIT);
        }
        Double minScore = request.minScore();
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
        String corpus = request.corpus();
        if (corpus != null && !corpus.isBlank()) {
            spec.param(CorpusKeys.CTX_CORPUS, corpus);
        }
        DramaFilter filter = request.filter();
        if (filter != null) {
            spec.param(
                    CorpusKeys.CTX_FILTER,
                    new FilterSpec(filter.character(), filter.act(), filter.scene(), null));
        }
    }
}
