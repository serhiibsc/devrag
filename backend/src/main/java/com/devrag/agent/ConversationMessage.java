package com.devrag.agent;

import com.devrag.common.Citation;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A single stored turn returned when a sidebar conversation is reopened: {@code role} is the Spring
 * AI message-type value ({@code user} / {@code assistant} / {@code system}), {@code text} the
 * message body (with the trailing {@code CITED:} marker stripped). {@code citations} carries the
 * server-hydrated sources for an assistant turn — chat memory does not keep them — and is null for
 * user turns or assistant turns answered before citation persistence existed.
 */
public record ConversationMessage(String role, String text, @Nullable List<Citation> citations) {

    public ConversationMessage(String role, String text) {
        this(role, text, null);
    }
}
