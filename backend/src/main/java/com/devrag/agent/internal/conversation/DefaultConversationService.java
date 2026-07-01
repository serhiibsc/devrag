package com.devrag.agent.internal.conversation;

import com.devrag.agent.ConversationMessage;
import com.devrag.agent.ConversationService;
import com.devrag.agent.ConversationSummary;
import com.devrag.common.Citation;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.stereotype.Service;

/**
 * Profile-agnostic {@link ConversationService} over a profile-gated {@link ConversationStore}
 * (Redis on {@code cloud}, in-memory off it) — the same seam shape as {@code ChatMemory} over
 * {@code ChatMemoryRepository}. Message text is read back from the {@link ChatMemoryRepository}
 * (the single source of truth for turns); the store owns sidebar metadata <em>and</em> per-turn
 * citations, which chat memory does not keep.
 *
 * <p>Replay stitches the two: the assistant message text (its trailing {@code CITED:} marker
 * stripped) comes from chat memory, its sources from the store. Because the chat-memory window
 * drops the <em>oldest</em> turns, citations are aligned from the back — the most recent assistant
 * messages map to the most recent citation entries. A {@link Caffeine} read-through cache fronts
 * the store lookup so repeated reopens of a conversation don't re-hit Redis; it is invalidated
 * whenever a new turn's citations are recorded or the conversation is deleted.
 */
@Slf4j
@Service
class DefaultConversationService implements ConversationService {

    /**
     * Trailing {@code CITED: [..]} marker the streaming prompt appends (ADR-015); stripped on
     * replay.
     */
    private static final Pattern CITED_LINE = Pattern.compile("\\s*CITED:\\s*\\[[^\\]]*]\\s*$");

    private final ConversationStore store;
    private final ConversationTitleService titles;
    private final ChatMemoryRepository chatMemory;
    private final Cache<String, List<List<Citation>>> citationsCache =
            Caffeine.newBuilder()
                    .maximumSize(1_000)
                    .expireAfterAccess(Duration.ofMinutes(30))
                    .build();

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
    public void recordCitations(@Nullable String conversationId, List<Citation> citations) {
        if (conversationId == null || conversationId.isBlank()) {
            return;
        }
        try {
            store.appendCitations(conversationId, citations);
            citationsCache.invalidate(conversationId);
        } catch (RuntimeException e) {
            log.warn("recordCitations failed conv={} err={}", conversationId, e.getMessage());
        }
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
        List<Message> mem = chatMemory.findByConversationId(conversationId);
        List<List<Citation>> turnCitations = citationsCache.get(conversationId, store::citations);

        // Back-alignment: windowing drops oldest turns, so the k-th assistant message *from the
        // end*
        // pairs with the k-th citation entry from the end. offset ≥ 0 when more citations survive
        // than messages shown; negative (older-than-persistence turns) leaves the front unsourced.
        long assistantShown = mem.stream().filter(DefaultConversationService::isAssistant).count();
        int offset = turnCitations.size() - (int) assistantShown;

        List<ConversationMessage> out = new ArrayList<>(mem.size());
        int seenAssistant = 0;
        for (Message m : mem) {
            String role = m.getMessageType().getValue();
            String text = Objects.requireNonNullElse(m.getText(), "");
            if (isAssistant(m)) {
                int idx = offset + seenAssistant;
                List<Citation> cits =
                        idx >= 0 && idx < turnCitations.size() ? turnCitations.get(idx) : null;
                out.add(new ConversationMessage(role, stripCitedLine(text), cits));
                seenAssistant++;
            } else {
                out.add(new ConversationMessage(role, text, null));
            }
        }
        return out;
    }

    @Override
    public boolean delete(String browserId, String conversationId) {
        if (browserId.isBlank()) {
            return false;
        }
        boolean owned = store.delete(browserId, conversationId);
        if (owned) {
            citationsCache.invalidate(conversationId);
            try {
                chatMemory.deleteByConversationId(conversationId);
            } catch (RuntimeException e) {
                log.warn(
                        "conv memory delete failed conv={} err={}", conversationId, e.getMessage());
            }
        }
        return owned;
    }

    private static boolean isAssistant(Message m) {
        return m.getMessageType() == MessageType.ASSISTANT;
    }

    private static String stripCitedLine(String text) {
        return CITED_LINE.matcher(text).replaceAll("").stripTrailing();
    }
}
