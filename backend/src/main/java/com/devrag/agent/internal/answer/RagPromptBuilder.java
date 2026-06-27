package com.devrag.agent.internal.answer;

import com.devrag.agent.RoutingKeys;
import com.devrag.agent.internal.routing.PreRetrievalClassificationAdvisor;
import com.devrag.common.QueryRequest;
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

    public RagPromptBuilder(
            RetrievalAugmentationAdvisor ragAdvisor,
            PreRetrievalClassificationAdvisor classificationAdvisor,
            MessageChatMemoryAdvisor memoryAdvisor) {
        this.ragAdvisor = ragAdvisor;
        this.classificationAdvisor = classificationAdvisor;
        this.memoryAdvisor = memoryAdvisor;
    }

    public ChatClient.ChatClientRequestSpec build(
            QueryRequest request, ChatClient client, String systemPromptText) {
        Integer topK = request.topK();
        Double minScore = request.minScore();
        String sessionId = request.sessionId();
        return client.prompt()
                .advisors(
                        spec -> {
                            // Inline (not a `withMemory` boolean) so NullAway narrows sessionId to
                            // non-null inside the branch for the CONVERSATION_ID param.
                            if (sessionId != null && !sessionId.isBlank()) {
                                spec.advisors(classificationAdvisor, memoryAdvisor, ragAdvisor);
                                spec.param(ChatMemory.CONVERSATION_ID, sessionId);
                            } else {
                                spec.advisors(classificationAdvisor, ragAdvisor);
                            }
                            if (topK != null) {
                                spec.param(RoutingKeys.CTX_TOP_K, topK);
                                spec.param(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_EXPLICIT);
                            }
                            if (minScore != null) {
                                spec.param(RoutingKeys.CTX_MIN_SCORE, minScore);
                            }
                        })
                .system(systemPromptText)
                // Positional contract: the current question is set LAST. At runtime the memory
                // advisor (order -50) prepends conversation history BEFORE this message, and RAA
                // (order 0) augments the LAST user message with retrieved context. If the message
                // ordering ever changes so this is no longer last, RAA would augment the wrong one.
                .user(request.query());
    }
}
