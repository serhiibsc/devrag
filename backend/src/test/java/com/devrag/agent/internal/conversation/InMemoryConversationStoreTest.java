package com.devrag.agent.internal.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import com.devrag.agent.ConversationSummary;
import org.junit.jupiter.api.Test;

/**
 * Locks the off-{@code cloud} store's contract — first-turn detection, generate-once titling, and
 * (the security-relevant property) strict per-browser isolation: one browser can never list, own,
 * or delete another browser's conversations.
 */
class InMemoryConversationStoreTest {

    private final InMemoryConversationStore store = new InMemoryConversationStore();

    @Test
    void upsert_reportsFirstTurnOnceThenFalse() {
        assertThat(store.upsert("browserA", "conv-1")).isTrue();
        assertThat(store.upsert("browserA", "conv-1")).isFalse();
    }

    @Test
    void setTitleIfAbsent_isGenerateOnce() {
        store.upsert("browserA", "conv-1");
        store.setTitleIfAbsent("conv-1", "First Title");
        store.setTitleIfAbsent("conv-1", "Second Title");

        assertThat(titleOf("browserA", "conv-1")).isEqualTo("First Title");
    }

    @Test
    void list_isScopedToBrowserAndExcludesOthers() {
        store.upsert("browserA", "conv-a1");
        store.upsert("browserA", "conv-a2");
        store.upsert("browserB", "conv-b1");

        assertThat(store.list("browserA"))
                .extracting(ConversationSummary::id)
                .containsExactlyInAnyOrder("conv-a1", "conv-a2");
        assertThat(store.list("browserB"))
                .extracting(ConversationSummary::id)
                .containsExactly("conv-b1");
        assertThat(store.list("browserUnknown")).isEmpty();
    }

    @Test
    void owns_isTrueOnlyForTheOwningBrowser() {
        store.upsert("browserA", "conv-1");

        assertThat(store.owns("browserA", "conv-1")).isTrue();
        assertThat(store.owns("browserB", "conv-1")).isFalse();
        assertThat(store.owns("browserA", "conv-missing")).isFalse();
    }

    @Test
    void delete_refusesNonOwnerThenSucceedsForOwner() {
        store.upsert("browserA", "conv-1");

        assertThat(store.delete("browserB", "conv-1")).isFalse();
        assertThat(store.owns("browserA", "conv-1")).isTrue();

        assertThat(store.delete("browserA", "conv-1")).isTrue();
        assertThat(store.list("browserA")).isEmpty();
    }

    private String titleOf(String browserId, String conversationId) {
        return store.list(browserId).stream()
                .filter(c -> c.id().equals(conversationId))
                .map(ConversationSummary::title)
                .findFirst()
                .orElse(null);
    }
}
