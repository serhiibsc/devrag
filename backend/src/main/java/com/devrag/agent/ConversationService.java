package com.devrag.agent;

import com.devrag.common.Citation;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Browser-scoped conversation management for the chat sidebar — the cloud-safe counterpart to the
 * unauthenticated, cross-session {@code AdminConversationController} (which stays
 * {@code @Profile("!cloud")}). Every operation is keyed by an opaque {@code browserId} (minted in
 * the browser's localStorage) so one browser can only ever see or mutate its own conversations.
 *
 * <p>Scoping note: {@code browserId} is a guessable client-supplied id, not authentication — it is
 * a deliberate "public demo, per-browser isolation" posture (ADR-017), not real multi-tenancy. Real
 * isolation needs auth, which is out of scope.
 *
 * <p>Metadata (title / timestamps) lives beside the chat-memory window — Redis on {@code cloud},
 * in-memory off it — mirroring the {@code ChatMemoryRepository} profile split (ADR-016).
 */
public interface ConversationService {

    /**
     * Records activity on a conversation: bumps its last-activity timestamp and, on the very first
     * turn, asynchronously generates a ≤3-word title from {@code firstUserMessage} (generate-once).
     * Best-effort and non-blocking — never throws and adds no latency to the answer path. No-op
     * when either id is blank (e.g. an MCP/session-less call carries no {@code browserId}).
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
     * Persists one answer turn's hydrated citations so a reopened conversation can render its
     * sources (chat memory keeps only message text). Append-only, in answer order — every answer
     * that stores an assistant message must record exactly one entry (empty list when none) so
     * replay stays aligned. Best-effort; never throws on the answer path. No-op when {@code
     * conversationId} is blank (MCP / session-less calls).
     */
    void recordCitations(@Nullable String conversationId, List<Citation> citations);
}
