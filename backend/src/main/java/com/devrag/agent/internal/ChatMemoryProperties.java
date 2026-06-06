package com.devrag.agent.internal;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * {@code app.chat.memory.*} (ADR-015 D7.7). {@code window} caps the {@code MessageWindowChatMemory}
 * message count for the REST conversation history. In-memory only — Cloud Run scale-to-zero loses
 * memory by design (ADR-004 Day-7 amendment).
 */
@Validated
@ConfigurationProperties("app.chat.memory")
record ChatMemoryProperties(@DefaultValue("20") @Min(1) @Max(100) int window) {}
