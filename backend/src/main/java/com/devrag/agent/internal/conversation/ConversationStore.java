package com.devrag.agent.internal.conversation;

import com.devrag.agent.ConversationSummary;
import com.devrag.common.Citation;
import java.util.List;

/**
 * Persistence seam for conversation metadata (title + timestamps + owning browser) plus per-turn
 * citations, mirroring the {@code ChatMemoryRepository} profile split: {@code
 * RedisConversationStore} on {@code cloud}, {@code InMemoryConversationStore} off it. Message
 * <em>text</em> stays in chat memory; the store tracks what the sidebar needs and the hydrated
 * {@code Citation}s that chat memory does not keep (so a reopened conversation can render its
 * sources). All operations are fail-soft: a backing-store hiccup degrades the sidebar / sources,
 * never the chat path.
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

    /** Removes the conversation's metadata + citations; {@code true} iff this browser owned it. */
    boolean delete(String browserId, String conversationId);

    /** Appends one answer turn's hydrated citations (in answer order; empty list is valid). */
    void appendCitations(String conversationId, List<Citation> citations);

    /** Every answer turn's citations for the conversation, in order (empty if none/expired). */
    List<List<Citation>> citations(String conversationId);
}
