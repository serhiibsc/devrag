package com.devrag.common;

import lombok.experimental.UtilityClass;

/**
 * Pinned Claude model identifiers shared across modules — single source of truth so the pin can't
 * drift between the agent's cheap helper calls and the eval judges (cf. {@link Mdc}). The Sonnet
 * answer model is NOT pinned here: it is the Spring AI autoconfig default ({@code
 * spring.ai.anthropic.chat.options.model}), so the answer path stays config-driven.
 */
@UtilityClass
public class LlmModels {

    /**
     * Cheap Haiku model for non-answer LLM calls: query classification / decomposition (agent's
     * {@code @Qualifier("classifier")} client) and the offline eval judges (faithfulness /
     * relevance / correctness). Kept off the Sonnet answer path so judging never contends with it.
     */
    public static final String HAIKU = "claude-haiku-4-5-20251001";
}
