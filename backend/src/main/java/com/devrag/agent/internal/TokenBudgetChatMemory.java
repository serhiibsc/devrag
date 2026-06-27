package com.devrag.agent.internal;

import java.util.List;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.Message;

/**
 * {@link ChatMemory} decorator that caps the loaded history by an estimated TOKEN budget (#6), on
 * top of the delegate's message-count window. {@code MessageWindowChatMemory} bounds the number of
 * messages but not their size, so 20 long turns could still push the prompt past the context window
 * (and the cost ceiling). On {@link #get} this keeps the most-recent suffix of messages whose
 * combined estimate fits {@code maxTokens} (always at least the last message); writes pass through
 * unchanged so the durable window is untouched.
 *
 * <p>Token count is a cheap heuristic (~4 chars/token); the goal is a bound, not exact accounting.
 */
class TokenBudgetChatMemory implements ChatMemory {

    private static final int CHARS_PER_TOKEN = 4;

    private final ChatMemory delegate;
    private final int maxTokens;

    TokenBudgetChatMemory(ChatMemory delegate, int maxTokens) {
        this.delegate = delegate;
        this.maxTokens = maxTokens;
    }

    @Override
    public void add(String conversationId, List<Message> messages) {
        delegate.add(conversationId, messages);
    }

    @Override
    public List<Message> get(String conversationId) {
        return trimToBudget(delegate.get(conversationId), maxTokens);
    }

    @Override
    public void clear(String conversationId) {
        delegate.clear(conversationId);
    }

    /**
     * Keeps the longest most-recent suffix within {@code maxTokens} (always ≥ the last message).
     */
    static List<Message> trimToBudget(List<Message> messages, int maxTokens) {
        if (messages.isEmpty()) {
            return messages;
        }
        int total = 0;
        int firstKept = messages.size();
        for (int i = messages.size() - 1; i >= 0; i--) {
            int est = estimateTokens(messages.get(i));
            boolean isLast = i == messages.size() - 1;
            if (!isLast && total + est > maxTokens) {
                break;
            }
            total += est;
            firstKept = i;
        }
        return List.copyOf(messages.subList(firstKept, messages.size()));
    }

    private static int estimateTokens(Message message) {
        String text = message.getText();
        return text == null || text.isEmpty()
                ? 0
                : (text.length() + CHARS_PER_TOKEN - 1) / CHARS_PER_TOKEN;
    }
}
