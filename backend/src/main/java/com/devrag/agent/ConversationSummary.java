package com.devrag.agent;

import org.jspecify.annotations.Nullable;

/**
 * One conversation-sidebar row: id, ≤3-word auto-title (null until the title call lands), and
 * last-activity epoch millis (orders the list newest-first).
 */
public record ConversationSummary(String id, @Nullable String title, long updatedAt) {}
