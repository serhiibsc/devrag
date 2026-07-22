package com.devrag.agent;

import com.devrag.common.Citation;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Browser-scoped conversation management for the chat sidebar, keyed by an opaque {@code browserId}
 * (minted in localStorage) so a browser only sees its own conversations. This is per-browser
 * isolation for a public demo, not authentication. Metadata lives beside the chat-memory window
 * (Redis on {@code cloud}, in-memory off it).
 */
public interface ConversationService {

    /**
     * Bumps the conversation's last-activity timestamp and, on the first turn, asynchronously
     * generates a ≤3-word title. Best-effort, non-blocking, never throws; no-op when either id is
     * blank.
     */
    void recordTurn(String browserId, String conversationId, String firstUserMessage);

    /** This browser's conversations, newest first. */
    List<ConversationSummary> list(String browserId);

    /**
     * Stored turns for one conversation, or {@code null} when this browser does not own it (the
     * controller maps {@code null} → 404, so a caller can't probe another browser's conversations).
     */
    @Nullable List<ConversationMessage> messages(String browserId, String conversationId);

    /**
     * Deletes the conversation (metadata + chat-memory window); {@code true} iff this browser owned
     * it.
     */
    boolean delete(String browserId, String conversationId);

    /**
     * Persists one answer turn's citations (chat memory keeps only text). Append-only, exactly one
     * entry per assistant message (empty when none) so replay stays aligned. Best-effort; no-op
     * when {@code conversationId} is blank.
     */
    void recordCitations(@Nullable String conversationId, List<Citation> citations);
}
