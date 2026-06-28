package com.devrag.api;

import com.devrag.agent.ConversationMessage;
import com.devrag.agent.ConversationService;
import com.devrag.agent.ConversationSummary;
import com.devrag.common.Mdc;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Browser-scoped conversation sidebar surface — the cloud-safe REST API the React sidebar reads
 * (list / reopen / delete). Distinct from {@code AdminConversationController}, which is
 * {@code @Profile("!cloud")}, unauthenticated, and cross-session (it would expose <em>every</em>
 * browser's chats): this controller is profile-agnostic and every call is scoped by the {@code
 * X-Browser-Id} header, so a browser only sees its own conversations.
 *
 * <p>{@code X-Browser-Id} is a guessable client id, not authentication — a deliberate "public demo,
 * per-browser isolation" posture (ADR-017), not real multi-tenancy.
 */
@RestController
@RequestMapping("/api/conversations")
class ConversationController {

    private final ConversationService conversations;

    ConversationController(ConversationService conversations) {
        this.conversations = conversations;
    }

    @GetMapping
    List<ConversationSummary> list(@RequestHeader(Mdc.BROWSER_ID_HEADER) String browserId) {
        return conversations.list(browserId);
    }

    @GetMapping("/{id}")
    ResponseEntity<List<ConversationMessage>> messages(
            @PathVariable String id, @RequestHeader(Mdc.BROWSER_ID_HEADER) String browserId) {
        // null = not this browser's conversation; 404 (don't disclose another browser's ids).
        @Nullable List<ConversationMessage> turns = conversations.messages(browserId, id);
        return turns == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(turns);
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(
            @PathVariable String id, @RequestHeader(Mdc.BROWSER_ID_HEADER) String browserId) {
        return conversations.delete(browserId, id)
                ? ResponseEntity.noContent().build()
                : ResponseEntity.notFound().build();
    }
}
