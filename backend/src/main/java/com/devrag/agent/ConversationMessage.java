package com.devrag.agent;

import com.devrag.common.Citation;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A stored turn returned when a conversation is reopened: {@code role} ({@code user}/{@code
 * assistant}/{@code system}), {@code text} (trailing {@code CITED:} marker stripped), and {@code
 * citations} (server-hydrated sources for an assistant turn; null otherwise).
 */
public record ConversationMessage(String role, String text, @Nullable List<Citation> citations) {

    public ConversationMessage(String role, String text) {
        this(role, text, null);
    }
}
