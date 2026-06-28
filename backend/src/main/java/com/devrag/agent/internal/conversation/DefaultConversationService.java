package com.devrag.agent.internal.conversation;

import com.devrag.agent.ConversationMessage;
import com.devrag.agent.ConversationService;
import com.devrag.agent.ConversationSummary;
import java.util.List;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.stereotype.Service;

/**
 * Profile-agnostic {@link ConversationService} over a profile-gated {@link ConversationStore}
 * (Redis on {@code cloud}, in-memory off it) — the same seam shape as {@code ChatMemory} over
 * {@code ChatMemoryRepository}. Message text is read back from the {@link ChatMemoryRepository}
 * (the single source of truth for turns); the store only owns sidebar metadata.
 */
@Slf4j
@Service
class DefaultConversationService implements ConversationService {

    private final ConversationStore store;
    private final ConversationTitleService titles;
    private final ChatMemoryRepository chatMemory;

    DefaultConversationService(
            ConversationStore store,
            ConversationTitleService titles,
            ChatMemoryRepository chatMemory) {
        this.store = store;
        this.titles = titles;
        this.chatMemory = chatMemory;
    }

    @Override
    public void recordTurn(String browserId, String conversationId, String firstUserMessage) {
        if (browserId.isBlank() || conversationId.isBlank()) {
            return;
        }
        // Off the answer path entirely: the metadata upsert is cheap but the first-turn title is a
        // Haiku call, so the whole thing runs on a virtual thread. The sidebar refreshes only after
        // the (multi-second) answer streams, by which point this has long since landed.
        Thread.startVirtualThread(
                () -> {
                    try {
                        boolean firstTurn = store.upsert(browserId, conversationId);
                        if (firstTurn) {
                            store.setTitleIfAbsent(
                                    conversationId, titles.titleFor(firstUserMessage));
                        }
                    } catch (RuntimeException e) {
                        log.warn(
                                "recordTurn failed conv={} err={}", conversationId, e.getMessage());
                    }
                });
    }

    @Override
    public List<ConversationSummary> list(String browserId) {
        return browserId.isBlank() ? List.of() : store.list(browserId);
    }

    @Override
    public @Nullable List<ConversationMessage> messages(String browserId, String conversationId) {
        if (browserId.isBlank() || !store.owns(browserId, conversationId)) {
            return null;
        }
        return chatMemory.findByConversationId(conversationId).stream()
                .map(
                        m ->
                                new ConversationMessage(
                                        m.getMessageType().getValue(),
                                        Objects.requireNonNullElse(m.getText(), "")))
                .toList();
    }

    @Override
    public boolean delete(String browserId, String conversationId) {
        if (browserId.isBlank()) {
            return false;
        }
        boolean owned = store.delete(browserId, conversationId);
        if (owned) {
            try {
                chatMemory.deleteByConversationId(conversationId);
            } catch (RuntimeException e) {
                log.warn(
                        "conv memory delete failed conv={} err={}", conversationId, e.getMessage());
            }
        }
        return owned;
    }
}
