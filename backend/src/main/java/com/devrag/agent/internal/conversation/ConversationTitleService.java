package com.devrag.agent.internal.conversation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
 * Generates a ≤3-word conversation title from the first user message via the cheap Haiku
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
    private static final int MAX_WORDS = 3;
    private static final String EMPTY_FALLBACK = "New Chat";

    private final ChatClient classifier;
    private final String systemPrompt;

    ConversationTitleService(
            @Qualifier("classifier") ChatClient classifier,
            @Value("classpath:prompts/conversation-title.md") Resource promptResource) {
        this.classifier = classifier;
        this.systemPrompt = load(promptResource).replace("{format}", CONVERTER.getFormat());
    }

    String titleFor(String firstUserMessage) {
        try {
            String raw =
                    Objects.requireNonNullElse(
                            classifier
                                    .prompt()
                                    .system(systemPrompt)
                                    .user(firstUserMessage)
                                    .call()
                                    .content(),
                            "");
            TitleResponse parsed = CONVERTER.convert(raw);
            String cleaned = clean(parsed == null ? null : parsed.title());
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
        String stripped = candidate.replaceAll("[^\\p{L}\\p{Nd} ]", " ").trim();
        return Arrays.stream(stripped.split("\\s+"))
                .filter(w -> !w.isBlank())
                .limit(MAX_WORDS)
                .reduce((a, b) -> a + " " + b)
                .orElse("");
    }

    private static String fallback(String firstUserMessage) {
        String cleaned = clean(firstUserMessage);
        return cleaned.isBlank() ? EMPTY_FALLBACK : cleaned;
    }

    private static String load(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load " + resource.getFilename(), e);
        }
    }
}
