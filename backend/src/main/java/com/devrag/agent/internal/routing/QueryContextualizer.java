package com.devrag.agent.internal.routing;

import com.devrag.agent.internal.Prompts;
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
 * Conversational query contextualization ("condense question"): rewrites a follow-up into a
 * STANDALONE query using recent history before retrieval, so "how do I disable them?" becomes "how
 * to disable Quarkus dev services" and retrieves the right docs. Retrieval is otherwise
 * history-blind (the classifier runs before the memory advisor), so anaphora follow-ups retrieve
 * poorly and grounding then refuses them.
 *
 * <p>A cheap Haiku call (the {@code @Qualifier("classifier")} client) reading history straight from
 * {@link ChatMemory}; fail-safe — any miss returns the raw query, so a blip never breaks the
 * request. No-op on the first turn and for session-less / MCP calls.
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
        this.systemPrompt = Prompts.render(promptResource, CONVERTER);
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
            var history = chatMemory.get(conversationId);
            if (history.isEmpty()) {
                return rawQuery; // first turn — nothing to resolve
            }
            var standalone =
                    rewrite(renderHistory(history) + "\n\nLatest user message: " + rawQuery);
            if (standalone == null || standalone.isBlank()) {
                return rawQuery;
            }
            var result = standalone.strip();
            log.debug("query-contextualized raw='{}' standalone='{}'", rawQuery, result);
            return result;
        } catch (RuntimeException e) {
            log.warn("query-contextualize-failed raw='{}' err={}", rawQuery, e.getMessage());
            return rawQuery;
        }
    }

    /** One Haiku call → the standalone rewrite, or null when the model returned nothing usable. */
    private @Nullable String rewrite(String userMessage) {
        var raw =
                Objects.requireNonNullElse(
                        classifierClient
                                .prompt()
                                .system(systemPrompt)
                                .user(userMessage)
                                .call()
                                .content(),
                        "");
        var parsed = CONVERTER.convert(raw);
        return parsed == null ? null : parsed.standaloneQuery();
    }

    private static String renderHistory(List<Message> history) {
        int from = Math.max(0, history.size() - MAX_HISTORY_MESSAGES);
        var sb = new StringBuilder("Conversation so far:");
        for (var message : history.subList(from, history.size())) {
            var role = message.getMessageType().getValue();
            var text = Objects.requireNonNullElse(message.getText(), "").strip();
            if (text.length() > MAX_MESSAGE_CHARS) {
                text = text.substring(0, MAX_MESSAGE_CHARS) + "…";
            }
            sb.append("\n[").append(role).append("] ").append(text);
        }
        return sb.toString();
    }
}
