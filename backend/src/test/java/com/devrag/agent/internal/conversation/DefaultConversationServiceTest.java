package com.devrag.agent.internal.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.devrag.agent.ConversationMessage;
import com.devrag.common.Citation;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;

/**
 * Replay stitching (the riskiest part of citation persistence): assistant turns get their persisted
 * citations with the trailing {@code CITED:} marker stripped, and — because the chat-memory window
 * drops the oldest turns — citations align from the back so the most recent message maps to the
 * most recent citation entry. A real {@link InMemoryConversationStore} backs the citations; chat
 * memory is mocked to control what the window returns.
 */
class DefaultConversationServiceTest {

    private static final String BROWSER = "b1";
    private static final String CONV = "c1";

    private final ChatMemoryRepository chatMemory = mock(ChatMemoryRepository.class);
    private final ConversationTitleService titles = mock(ConversationTitleService.class);
    private final InMemoryConversationStore store = new InMemoryConversationStore();
    private final DefaultConversationService service =
            new DefaultConversationService(store, titles, chatMemory);

    private static Citation cite(int id) {
        return new Citation(id, "T" + id, "sec", "http://u/" + id, null, "snip", 0.9, null);
    }

    @Test
    void replay_stripsCitedLineAndAttachesCitationsToAssistantTurns() {
        store.upsert(BROWSER, CONV);
        store.appendCitations(CONV, List.of(cite(1), cite(2)));
        List<Message> mem =
                List.of(
                        new UserMessage("who is Hamlet?"),
                        new AssistantMessage("Hamlet is a prince.\nCITED: [1, 2]"));
        when(chatMemory.findByConversationId(CONV)).thenReturn(mem);

        List<ConversationMessage> out = service.messages(BROWSER, CONV);

        assertThat(out).hasSize(2);
        assertThat(out.get(0).role()).isEqualTo("user");
        assertThat(out.get(0).citations()).isNull();
        assertThat(out.get(1).role()).isEqualTo("assistant");
        assertThat(out.get(1).text()).isEqualTo("Hamlet is a prince.");
        assertThat(out.get(1).citations()).extracting(Citation::id).containsExactly(1, 2);
    }

    @Test
    void replay_alignsCitationsFromBackWhenWindowDroppedOldTurns() {
        store.upsert(BROWSER, CONV);
        // Three answers recorded, but the memory window retained only the last assistant turn.
        store.appendCitations(CONV, List.of(cite(1)));
        store.appendCitations(CONV, List.of(cite(2)));
        store.appendCitations(CONV, List.of(cite(3)));
        when(chatMemory.findByConversationId(CONV))
                .thenReturn(List.of(new UserMessage("q3"), new AssistantMessage("a3\nCITED: [3]")));

        List<ConversationMessage> out = service.messages(BROWSER, CONV);

        assertThat(out.get(1).citations()).extracting(Citation::id).containsExactly(3);
    }

    @Test
    void replay_returnsNullWhenBrowserDoesNotOwnConversation() {
        assertThat(service.messages("other-browser", CONV)).isNull();
    }
}
