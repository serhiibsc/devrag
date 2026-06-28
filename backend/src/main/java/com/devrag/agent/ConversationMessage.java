package com.devrag.agent;

/**
 * A single stored turn returned when a sidebar conversation is reopened: {@code role} is the Spring
 * AI message-type value ({@code user} / {@code assistant} / {@code system}), {@code text} the
 * message body. Mirrors the admin surface's {@code MsgView} but is browser-scoped (ADR-016).
 */
public record ConversationMessage(String role, String text) {}
