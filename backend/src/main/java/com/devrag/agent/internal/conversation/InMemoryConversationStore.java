package com.devrag.agent.internal.conversation;

import com.devrag.agent.ConversationSummary;
import com.devrag.common.Citation;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Off-{@code cloud} conversation metadata store — a process-local map, the counterpart to {@code
 * InMemoryChatMemoryRepository}. Lost on restart by design (durability is the {@code cloud}/Redis
 * story); fine for local dev and tests.
 */
@Component
@Profile("!cloud")
class InMemoryConversationStore implements ConversationStore {

    private record Entry(
            String browserId, @Nullable String title, long createdAt, long updatedAt) {}

    private final Map<String, Entry> byConversation = new ConcurrentHashMap<>();
    private final Map<String, List<List<Citation>>> citationsByConversation =
            new ConcurrentHashMap<>();

    @Override
    public boolean upsert(String browserId, String conversationId) {
        long now = System.currentTimeMillis();
        var existing =
                byConversation.putIfAbsent(conversationId, new Entry(browserId, null, now, now));
        if (existing == null) {
            return true; // first turn
        }
        byConversation.put(
                conversationId,
                new Entry(existing.browserId(), existing.title(), existing.createdAt(), now));
        return false;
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
                .sorted(Comparator.comparingLong(InMemoryConversationStore::updatedAt).reversed())
                .map(InMemoryConversationStore::toSummary)
                .toList();
    }

    private static long updatedAt(Map.Entry<String, Entry> e) {
        return e.getValue().updatedAt();
    }

    private static ConversationSummary toSummary(Map.Entry<String, Entry> e) {
        return new ConversationSummary(e.getKey(), e.getValue().title(), e.getValue().updatedAt());
    }

    @Override
    public boolean owns(String browserId, String conversationId) {
        var e = byConversation.get(conversationId);
        return e != null && e.browserId().equals(browserId);
    }

    @Override
    public boolean delete(String browserId, String conversationId) {
        if (!owns(browserId, conversationId)) {
            return false;
        }
        byConversation.remove(conversationId);
        citationsByConversation.remove(conversationId);
        return true;
    }

    @Override
    public void appendCitations(String conversationId, List<Citation> citations) {
        citationsByConversation
                .computeIfAbsent(conversationId, id -> new CopyOnWriteArrayList<>())
                .add(List.copyOf(citations));
    }

    @Override
    public List<List<Citation>> citations(String conversationId) {
        var turns = citationsByConversation.get(conversationId);
        return turns == null ? List.of() : List.copyOf(turns);
    }
}
