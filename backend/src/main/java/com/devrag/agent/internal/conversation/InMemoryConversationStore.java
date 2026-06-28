package com.devrag.agent.internal.conversation;

import com.devrag.agent.ConversationSummary;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Off-{@code cloud} conversation metadata store — a process-local map, the counterpart to {@code
 * InMemoryChatMemoryRepository} (ADR-016). Lost on restart by design (Cloud Run durability is the
 * {@code cloud}/Redis story); fine for local dev and tests.
 */
@Component
@Profile("!cloud")
class InMemoryConversationStore implements ConversationStore {

    private record Entry(
            String browserId, @Nullable String title, long createdAt, long updatedAt) {}

    private final Map<String, Entry> byConversation = new ConcurrentHashMap<>();

    @Override
    public boolean upsert(String browserId, String conversationId) {
        var created = new boolean[1];
        byConversation.compute(
                conversationId,
                (id, existing) -> {
                    long now = System.currentTimeMillis();
                    if (existing == null) {
                        created[0] = true;
                        return new Entry(browserId, null, now, now);
                    }
                    return new Entry(
                            existing.browserId(), existing.title(), existing.createdAt(), now);
                });
        return created[0];
    }

    @Override
    public void setTitleIfAbsent(String conversationId, String title) {
        byConversation.computeIfPresent(
                conversationId,
                (id, e) ->
                        e.title() == null
                                ? new Entry(e.browserId(), title, e.createdAt(), e.updatedAt())
                                : e);
    }

    @Override
    public List<ConversationSummary> list(String browserId) {
        return byConversation.entrySet().stream()
                .filter(e -> e.getValue().browserId().equals(browserId))
                .sorted(
                        Comparator.comparingLong(
                                        (Map.Entry<String, Entry> e) -> e.getValue().updatedAt())
                                .reversed())
                .map(
                        e ->
                                new ConversationSummary(
                                        e.getKey(), e.getValue().title(), e.getValue().updatedAt()))
                .toList();
    }

    @Override
    public boolean owns(String browserId, String conversationId) {
        Entry e = byConversation.get(conversationId);
        return e != null && e.browserId().equals(browserId);
    }

    @Override
    public boolean delete(String browserId, String conversationId) {
        if (!owns(browserId, conversationId)) {
            return false;
        }
        byConversation.remove(conversationId);
        return true;
    }
}
