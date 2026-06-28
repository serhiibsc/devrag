package com.devrag.agent;

import org.jspecify.annotations.Nullable;

/**
 * One row in the conversation sidebar: the conversation id, its ≤3-word auto-title (null until the
 * Haiku title call lands — generated once from the first user turn), and the last-activity epoch
 * millis used to order the list newest-first.
 */
public record ConversationSummary(String id, @Nullable String title, long updatedAt) {}
