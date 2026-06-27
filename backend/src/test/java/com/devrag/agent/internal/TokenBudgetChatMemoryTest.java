package com.devrag.agent.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;

class TokenBudgetChatMemoryTest {

    /** ~4 chars/token: 40 chars ≈ 10 tokens. */
    private static Message msg(int chars) {
        return new UserMessage("x".repeat(chars));
    }

    @Test
    void emptyHistory_returnsEmpty() {
        assertThat(TokenBudgetChatMemory.trimToBudget(List.of(), 6000)).isEmpty();
    }

    @Test
    void withinBudget_keepsAll() {
        var messages = List.<Message>of(msg(40), msg(40), msg(40)); // ~30 tokens
        assertThat(TokenBudgetChatMemory.trimToBudget(messages, 6000)).hasSize(3);
    }

    @Test
    void overBudget_keepsMostRecentSuffix() {
        var older = msg(40); // ~10 tokens
        var mid = msg(40);
        var recent = msg(40);
        var messages = List.<Message>of(older, mid, recent);

        // Budget 25 tokens: recent(10) + mid(10) = 20 fit; adding older(10) → 30 > 25 → drop older.
        var kept = TokenBudgetChatMemory.trimToBudget(messages, 25);

        assertThat(kept).containsExactly(mid, recent);
    }

    @Test
    void singleOversizeMessage_isKeptAnyway() {
        var huge = msg(400); // ~100 tokens, over a tiny budget
        assertThat(TokenBudgetChatMemory.trimToBudget(List.of(huge), 10)).containsExactly(huge);
    }
}
