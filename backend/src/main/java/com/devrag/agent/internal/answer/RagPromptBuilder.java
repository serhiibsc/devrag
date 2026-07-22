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
 * Builds the prompt + advisor wiring shared by the sync and streaming paths (they differ only in
 * {@code systemPromptText}). The {@code MessageChatMemoryAdvisor} is added only when a non-blank
 * {@code sessionId} is present (it requires a non-null {@code CONVERSATION_ID}), so session-less /
 * MCP calls run without it. Advisor order is set by {@code getOrder()}, not insertion.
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
     * The advisor-wired prompt spec plus two client-facing signals: {@code interpretedQuery} (the
     * standalone query a follow-up was condensed to, or null) and {@code inferredFilter} (a display
     * label for an inferred drama filter, or null).
     */
    public record BuiltPrompt(
            ChatClient.ChatClientRequestSpec spec,
            @Nullable String interpretedQuery,
            @Nullable String inferredFilter) {}

    public BuiltPrompt build(QueryRequest request, ChatClient client, String systemPromptText) {
        // Condense follow-ups to a standalone query for retrieval/classification, but keep the
        // VERBATIM message as the prompt so memory stores what the user typed. No-op on the first
        // turn / session-less / MCP.
        var userQuery = contextualizer.contextualize(request.query(), request.sessionId());
        String interpretedQuery = userQuery.equals(request.query()) ? null : userQuery;

        // Infer the drama filter per-turn (when the drama corpus is pinned and no explicit filter
        // was given) — replaces the manual dropdown; can't carry a stale filter into a follow-up.
        var filter = effectiveFilter(request, userQuery);
        var inferredFilter = inferredFilterLabel(request, filter);

        // Scope the refusal redirect to THIS request's corpora, so a pinned Quarkus chat never
        // advertises Shakespeare (and vice versa).
        var scopedSystem = systemPromptText.replace("{corpusScope}", scopeFor(request.corpus()));
        var requestSpec =
                client.prompt()
                        .advisors(
                                spec -> configureAdvisors(spec, request, interpretedQuery, filter))
                        .system(scopedSystem)
                        // Set LAST: RAA augments the last user message, so message order matters.
                        // Verbatim (not the rewrite) — memory/replay show what the user typed.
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

    /**
     * A user-facing chip label for an INFERRED filter, e.g. {@code "Macbeth (play), Shylock
     * (character)"}. Display only — the {@code (play)}/{@code (character)} qualifiers disambiguate
     * a dual name and speaker keys are title-cased; the {@link FilterSpec} keeps its exact values.
     */
    private static @Nullable String inferredFilterLabel(QueryRequest request, FilterSpec filter) {
        if (request.filter() != null || filter.isEmpty()) {
            return null; // an explicit filter isn't "interpreted"; empty → no chip
        }
        var parts = new ArrayList<String>();
        if (filter.play() != null) {
            parts.add(filter.play() + " (play)");
        }
        if (!filter.characters().isEmpty()) {
            var names = filter.characters().stream().map(RagPromptBuilder::titleCase).toList();
            var noun = names.size() == 1 ? "character" : "characters";
            parts.add(String.join(", ", names) + " (" + noun + ")");
        }
        if (filter.act() != null) {
            parts.add("Act " + filter.act());
        }
        if (filter.scene() != null) {
            parts.add("Scene " + filter.scene());
        }
        return String.join(", ", parts);
    }

    /**
     * Title-case an uppercased speaker key for display: SHYLOCK → Shylock, LADY MACBETH → Lady
     * Macbeth.
     */
    private static String titleCase(String upper) {
        var sb = new StringBuilder(upper.length());
        boolean startOfWord = true;
        for (int i = 0; i < upper.length(); i++) {
            char c = upper.charAt(i);
            sb.append(startOfWord ? Character.toUpperCase(c) : Character.toLowerCase(c));
            startOfWord = !Character.isLetterOrDigit(c);
        }
        return sb.toString();
    }

    /** Wrap a nullable single value as a 0- or 1-element list (for the explicit DramaFilter). */
    private static List<String> asList(@Nullable String value) {
        return value == null || value.isBlank() ? List.of() : List.of(value);
    }

    /**
     * The corpora a refusal may name — a pinned corpus scopes to itself, {@code auto} spans both,
     * anything else is Quarkus.
     */
    private static String scopeFor(@Nullable String corpus) {
        if (CorpusIds.DRAMA.equalsIgnoreCase(corpus)) {
            return "Shakespeare's plays";
        }
        if (CorpusIds.AUTO.equalsIgnoreCase(corpus)) {
            return "Quarkus and Shakespeare's plays";
        }
        return "Quarkus";
    }

    private void configureAdvisors(
            ChatClient.AdvisorSpec spec,
            QueryRequest request,
            @Nullable String interpretedQuery,
            FilterSpec filter) {
        var sessionId = request.sessionId();
        // Inline branch so NullAway narrows sessionId to non-null for the CONVERSATION_ID param.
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
        // Redirect retrieval/classification to the rewritten query (absent when nothing changed).
        if (interpretedQuery != null) {
            spec.param(RoutingKeys.CTX_RETRIEVAL_QUERY, interpretedQuery);
        }
        // A concrete corpus id pins it (router skips); "auto" triggers the router; null → default.
        var corpus = request.corpus();
        if (corpus != null && !corpus.isBlank()) {
            spec.param(CorpusKeys.CTX_CORPUS, corpus);
        }
        if (!filter.isEmpty()) {
            spec.param(CorpusKeys.CTX_FILTER, filter);
        }
    }
}
