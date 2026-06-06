package com.devrag.agent.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.InMemoryChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * Verifies the Day-7 memory wiring contract (ADR-015 D7.7): the default ChatClient carries {@code
 * MessageChatMemoryAdvisor} so two requests on the same {@code conversationId} share history, while
 * the {@code mcpStateless}-style client (no advisor) stays stateless — even with the same id. Uses
 * a real {@link ChatClient} over a recording {@link ChatModel}; no LLM/Qdrant required.
 */
class ChatMemoryWiringTest {

    private static final String SESSION = "sess-1";

    @Test
    void memoryClient_secondRequestSeesFirstExchange() {
        RecordingChatModel model = new RecordingChatModel();
        ChatClient client = ChatClient.builder(model).defaultAdvisors(memoryAdvisor()).build();

        model.enqueue("HTTPS is configured via quarkus.http.ssl-* properties.");
        client.prompt()
                .user("How do I configure HTTPS in Quarkus?")
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, SESSION))
                .call()
                .content();

        model.enqueue("Yes, the same key-store applies to TLS.");
        client.prompt()
                .user("Does that also cover TLS?")
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, SESSION))
                .call()
                .content();

        String secondPrompt = promptText(model.prompts.get(1));
        assertThat(secondPrompt)
                .contains("How do I configure HTTPS in Quarkus?")
                .contains("HTTPS is configured via quarkus.http.ssl-* properties.")
                .contains("Does that also cover TLS?");
    }

    @Test
    void statelessClient_secondRequestHasNoHistory_evenWithSameSessionId() {
        RecordingChatModel model = new RecordingChatModel();
        // No memory advisor — mirrors the mcpStateless bean.
        ChatClient client = ChatClient.builder(model).build();

        model.enqueue("First answer.");
        client.prompt()
                .user("First question?")
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, SESSION))
                .call()
                .content();

        model.enqueue("Second answer.");
        client.prompt()
                .user("Second question?")
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, SESSION))
                .call()
                .content();

        String secondPrompt = promptText(model.prompts.get(1));
        assertThat(secondPrompt)
                .contains("Second question?")
                .doesNotContain("First question?")
                .doesNotContain("First answer.");
    }

    private static MessageChatMemoryAdvisor memoryAdvisor() {
        ChatMemory memory =
                MessageWindowChatMemory.builder()
                        .chatMemoryRepository(new InMemoryChatMemoryRepository())
                        .maxMessages(20)
                        .build();
        return MessageChatMemoryAdvisor.builder(memory).build();
    }

    private static String promptText(Prompt prompt) {
        return prompt.getInstructions().stream()
                .map(Message::getText)
                .collect(Collectors.joining("\n"));
    }

    /** Records every {@link Prompt} it receives and replays a queue of canned answers. */
    private static final class RecordingChatModel implements ChatModel {
        private final List<Prompt> prompts = new ArrayList<>();
        private final Deque<String> answers = new ArrayDeque<>();

        void enqueue(String answer) {
            answers.add(answer);
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            prompts.add(prompt);
            String content = answers.isEmpty() ? "ok" : answers.poll();
            return new ChatResponse(List.of(new Generation(new AssistantMessage(content))));
        }

        @Override
        public ChatOptions getDefaultOptions() {
            return ChatOptions.builder().build();
        }
    }
}
