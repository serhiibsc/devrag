package com.devrag.agent.internal.conversation;

import com.devrag.agent.ConversationSummary;
import java.util.List;

/**
 * Persistence seam for conversation metadata (title + timestamps + owning browser), mirroring the
 * {@code ChatMemoryRepository} profile split: {@code RedisConversationStore} on {@code cloud},
 * {@code InMemoryConversationStore} off it. Holds no message text — that stays in chat memory; the
 * store only tracks what the sidebar needs (which conversations a browser owns, their titles, and
 * recency). All operations are fail-soft: a backing-store hiccup degrades the sidebar, never the
 * chat path.
 */
interface ConversationStore {

    /**
     * Upsert a turn's metadata; returns {@code true} iff this was the conversation's first turn.
     */
    boolean upsert(String browserId, String conversationId);

    /** Store the title only if none is set yet (enforces generate-once across concurrent turns). */
    void setTitleIfAbsent(String conversationId, String title);

    /** This browser's conversations, newest activity first. */
    List<ConversationSummary> list(String browserId);

    /** {@code true} iff {@code browserId} owns {@code conversationId}. */
    boolean owns(String browserId, String conversationId);

    /** Removes the conversation's metadata; {@code true} iff this browser owned it. */
    boolean delete(String browserId, String conversationId);
}
