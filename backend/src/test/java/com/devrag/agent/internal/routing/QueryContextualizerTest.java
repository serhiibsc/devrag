package com.devrag.agent.internal.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.core.io.ClassPathResource;

/**
 * Verifies the condense-question contract: rewrite a follow-up into a standalone query, but no-op
 * on the first turn / session-less calls / when disabled, and fall back to the raw query on any LLM
 * or parse failure (never throw, never call the LLM when there's nothing to resolve).
 */
@ExtendWith(MockitoExtension.class)
class QueryContextualizerTest {

    private static final String CONV = "conv-1";
    private static final List<Message> HISTORY =
            List.of(
                    new UserMessage("What are Quarkus Dev Services?"),
                    new AssistantMessage("Dev Services start containers in dev/test mode."));

    @Mock ChatClient classifierClient;
    @Mock ChatClient.ChatClientRequestSpec requestSpec;
    @Mock ChatClient.CallResponseSpec callSpec;
    @Mock ChatMemory chatMemory;

    private QueryContextualizer contextualizer(boolean enabled) {
        return new QueryContextualizer(
                classifierClient,
                chatMemory,
                new ClassPathResource("prompts/condense-question.md"),
                enabled);
    }

    private void stubLlm(String content) {
        when(classifierClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callSpec);
        when(callSpec.content()).thenReturn(content);
    }

    @Test
    void noConversationId_returnsRaw_withoutTouchingMemoryOrLlm() {
        String result = contextualizer(true).contextualize("how do I disable them?", null);

        assertThat(result).isEqualTo("how do I disable them?");
        verifyNoInteractions(chatMemory, classifierClient);
    }

    @Test
    void disabled_returnsRaw() {
        String result = contextualizer(false).contextualize("how do I disable them?", CONV);

        assertThat(result).isEqualTo("how do I disable them?");
        verifyNoInteractions(chatMemory, classifierClient);
    }

    @Test
    void firstTurn_emptyHistory_returnsRaw_withoutCallingLlm() {
        when(chatMemory.get(CONV)).thenReturn(List.of());

        String result = contextualizer(true).contextualize("What are Dev Services?", CONV);

        assertThat(result).isEqualTo("What are Dev Services?");
        verify(classifierClient, never()).prompt();
    }

    @Test
    void withHistory_returnsRewrittenStandaloneQuery() {
        when(chatMemory.get(CONV)).thenReturn(HISTORY);
        stubLlm("{\"standaloneQuery\":\"How do I disable Quarkus Dev Services?\"}");

        String result = contextualizer(true).contextualize("how do I disable them?", CONV);

        assertThat(result).isEqualTo("How do I disable Quarkus Dev Services?");
    }

    @Test
    void nonJsonResponse_fallsBackToRawQuery() {
        when(chatMemory.get(CONV)).thenReturn(HISTORY);
        stubLlm("Sure! You disable them with quarkus.devservices.enabled=false.");

        String result = contextualizer(true).contextualize("how do I disable them?", CONV);

        assertThat(result).isEqualTo("how do I disable them?");
    }

    @Test
    void llmFailure_fallsBackToRawQuery() {
        when(chatMemory.get(CONV)).thenReturn(HISTORY);
        when(classifierClient.prompt()).thenThrow(new RuntimeException("haiku down"));

        String result = contextualizer(true).contextualize("how do I disable them?", CONV);

        assertThat(result).isEqualTo("how do I disable them?");
    }
}
