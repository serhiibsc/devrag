package com.devrag.agent.internal.routing;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * Conversational query contextualization ("condense question"): rewrites a follow-up message into a
 * STANDALONE query using the recent conversation, BEFORE retrieval — so "how do I disable them?"
 * becomes "how to disable Quarkus dev services" and retrieves the right docs. This is what makes
 * multi-turn memory usable: retrieval is otherwise history-blind (the classifier runs before the
 * memory advisor), so anaphora follow-ups retrieve poorly and the grounding then refuses them.
 *
 * <p>Runs in {@code RagPromptBuilder} so the rewritten query becomes the user message every
 * downstream stage sees — classifier, decomposer, and both retrieval paths (single-query +
 * multi-hop sub-queries) — uniformly. Reads history straight from {@link ChatMemory} by {@code
 * conversationId} (not via advisor order). A cheap Haiku call (the {@code @Qualifier("classifier")}
 * client), mirroring {@code QueryClassifier}'s structured-output + fail-safe pattern: any miss
 * returns the raw query, so a contextualization blip never breaks the request. No-op on the first
 * turn (no history) and for session-less / MCP calls (stateless, invariant #1).
 */
@Slf4j
@Service
public class QueryContextualizer {

    private record StandaloneQuery(String standaloneQuery) {}

    private static final BeanOutputConverter<StandaloneQuery> CONVERTER =
            new BeanOutputConverter<>(StandaloneQuery.class);

    /** Last ~4 turns of context — enough to resolve references without bloating the Haiku call. */
    private static final int MAX_HISTORY_MESSAGES = 8;

    /** Truncate verbose assistant answers; the prior user questions carry most of the reference. */
    private static final int MAX_MESSAGE_CHARS = 400;

    private final ChatClient classifierClient;
    private final ChatMemory chatMemory;
    private final String systemPrompt;
    private final boolean enabled;

    QueryContextualizer(
            @Qualifier("classifier") ChatClient classifierClient,
            ChatMemory chatMemory,
            @Value("classpath:prompts/condense-question.md") Resource promptResource,
            @Value("${app.rag.contextualize.enabled:true}") boolean enabled) {
        this.classifierClient = classifierClient;
        this.chatMemory = chatMemory;
        this.systemPrompt = load(promptResource).replace("{format}", CONVERTER.getFormat());
        this.enabled = enabled;
    }

    /**
     * Returns a standalone query for retrieval, or {@code rawQuery} unchanged on the first turn,
     * for session-less calls, when disabled, or on any failure.
     */
    public String contextualize(String rawQuery, @Nullable String conversationId) {
        if (!enabled || conversationId == null || conversationId.isBlank()) {
            return rawQuery;
        }
        try {
            List<Message> history = chatMemory.get(conversationId);
            if (history.isEmpty()) {
                return rawQuery; // first turn — nothing to resolve
            }
            String userMessage = renderHistory(history) + "\n\nLatest user message: " + rawQuery;
            String raw =
                    Objects.requireNonNullElse(
                            classifierClient
                                    .prompt()
                                    .system(systemPrompt)
                                    .user(userMessage)
                                    .call()
                                    .content(),
                            "");
            StandaloneQuery parsed = CONVERTER.convert(raw);
            String standalone = parsed == null ? null : parsed.standaloneQuery();
            if (standalone == null || standalone.isBlank()) {
                return rawQuery;
            }
            String result = standalone.strip();
            log.debug("query-contextualized raw='{}' standalone='{}'", rawQuery, result);
            return result;
        } catch (RuntimeException e) {
            // A contextualization blip must never break the request — log + fall back to the raw
            // query.
            log.warn("query-contextualize-failed raw='{}' err={}", rawQuery, e.getMessage());
            return rawQuery;
        }
    }

    private static String renderHistory(List<Message> history) {
        int from = Math.max(0, history.size() - MAX_HISTORY_MESSAGES);
        StringBuilder sb = new StringBuilder("Conversation so far:");
        for (Message message : history.subList(from, history.size())) {
            String role = message.getMessageType().getValue();
            String text = Objects.requireNonNullElse(message.getText(), "").strip();
            if (text.length() > MAX_MESSAGE_CHARS) {
                text = text.substring(0, MAX_MESSAGE_CHARS) + "…";
            }
            sb.append("\n[").append(role).append("] ").append(text);
        }
        return sb.toString();
    }

    private static String load(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load " + resource.getFilename(), e);
        }
    }
}
