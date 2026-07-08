package com.devrag.agent.internal.conversation;

import com.devrag.agent.internal.Prompts;
import java.util.Arrays;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * Generates a short (≤6-word) conversation title from the first user message via the cheap Haiku
 * {@code @Qualifier("classifier")} client (the same one used for routing/decomposition), mirroring
 * {@code QueryClassifier}'s structured-output pattern. Never throws: a parse failure or LLM blip
 * falls back to the first few words of the question, so a conversation always gets a legible title.
 */
@Slf4j
@Service
class ConversationTitleService {

    private record TitleResponse(String title) {}

    private static final BeanOutputConverter<TitleResponse> CONVERTER =
            new BeanOutputConverter<>(TitleResponse.class);
    private static final int MAX_WORDS = 6;
    private static final String EMPTY_FALLBACK = "New Chat";

    private final ChatClient classifier;
    private final String systemPrompt;

    ConversationTitleService(
            @Qualifier("classifier") ChatClient classifier,
            @Value("classpath:prompts/conversation-title.md") Resource promptResource) {
        this.classifier = classifier;
        this.systemPrompt = Prompts.render(promptResource, CONVERTER);
    }

    String titleFor(String firstUserMessage) {
        try {
            var raw =
                    Objects.requireNonNullElse(
                            classifier
                                    .prompt()
                                    .system(systemPrompt)
                                    .user(firstUserMessage)
                                    .call()
                                    .content(),
                            "");
            var parsed = CONVERTER.convert(raw);
            var cleaned = clean(parsed == null ? null : parsed.title());
            return cleaned.isBlank() ? fallback(firstUserMessage) : cleaned;
        } catch (RuntimeException e) {
            log.warn("conversation-title generation failed err={}", e.getMessage());
            return fallback(firstUserMessage);
        }
    }

    /** Strip punctuation, collapse whitespace, and cap at {@value #MAX_WORDS} words. */
    private static String clean(@Nullable String candidate) {
        if (candidate == null) {
            return "";
        }
        var stripped = candidate.replaceAll("[^\\p{L}\\p{Nd} ]", " ").trim();
        return Arrays.stream(stripped.split("\\s+"))
                .filter(w -> !w.isBlank())
                .limit(MAX_WORDS)
                .reduce((a, b) -> a + " " + b)
                .orElse("");
    }

    private static String fallback(String firstUserMessage) {
        var cleaned = clean(firstUserMessage);
        return cleaned.isBlank() ? EMPTY_FALLBACK : cleaned;
    }
}
