package com.devrag.api;

import java.util.List;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.Message;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Operator view over stored REST conversations (ADR-016 D8.4). Injects the framework {@code
 * ChatMemoryRepository} bean directly — profile-gated to in-memory off {@code cloud}, Redis on
 * {@code cloud} — so the panel works against whichever repo is active.
 *
 * <p>This is a deliberate, scoped piercing of ADR-004's "memory opaque per-session" boundary: a
 * tracking/admin surface, not part of the chat path (which is unchanged). The chat path never reads
 * these endpoints.
 *
 * <p>No auth, so it is a <strong>single-user dev tool only</strong>: {@code @Profile("!cloud")}
 * keeps it off the public deployment, where these unauthenticated endpoints (enumerate sessions,
 * read any conversation, delete any conversation) would be a cross-user data-exposure + destructive
 * surface. If admin access on {@code cloud} is ever needed, it must land behind authentication
 * first.
 */
@RestController
@RequestMapping("/api/admin/conversations")
@Profile("!cloud")
class AdminConversationController {

    private final ChatMemoryRepository repository;

    AdminConversationController(ChatMemoryRepository repository) {
        this.repository = repository;
    }

    /** Tracked conversation ids (X-Session-Id values that have accumulated history). */
    @GetMapping
    List<String> list() {
        return repository.findConversationIds();
    }

    /** Full message history for one conversation, mapped off Spring AI {@code Message} types. */
    @GetMapping("/{id}")
    List<MsgView> view(@PathVariable String id) {
        return repository.findByConversationId(id).stream().map(MsgView::from).toList();
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@PathVariable String id) {
        repository.deleteByConversationId(id);
        return ResponseEntity.noContent().build();
    }

    /** Stable serialization shape — keeps Spring AI message types off the wire. */
    record MsgView(String role, String text) {
        static MsgView from(Message message) {
            return new MsgView(
                    message.getMessageType().getValue(),
                    java.util.Objects.requireNonNullElse(message.getText(), ""));
        }
    }
}
