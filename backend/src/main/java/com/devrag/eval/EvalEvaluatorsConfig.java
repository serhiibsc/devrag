package com.devrag.eval;

import com.devrag.common.LlmModels;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.evaluation.FactCheckingEvaluator;
import org.springframework.ai.chat.evaluation.RelevancyEvaluator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.Resource;

/**
 * Day-10 answer-quality evaluators (ADR-018) — the two <em>stock</em> Spring AI {@code Evaluator}s,
 * both built on the Haiku checker ({@link LlmModels#HAIKU}, the same cheap model the
 * {@code @Qualifier("classifier")} router/decomposer client uses) so judging never contends with
 * the Sonnet answer model:
 *
 * <ul>
 *   <li>{@link FactCheckingEvaluator} — grounded faithfulness: is the answer's claim supported by
 *       the retrieved context (the documents the answer was synthesized from)?
 *   <li>{@link RelevancyEvaluator} — answer relevance: is the response in line with that context
 *       for the query?
 * </ul>
 *
 * <p>Both GA evaluators take a {@link ChatClient.Builder} and call {@code .build()} per {@code
 * evaluate(...)}. Each {@code @Bean} method receives its own fresh, prototype-scoped
 * auto-configured builder (Spring AI declares {@code ChatClient.Builder}
 * {@code @Scope("prototype")} + {@code @ConditionalOnMissingBean}), pinned here to the Haiku model.
 * We deliberately do NOT expose a {@code @Qualifier("classifier") ChatClient.Builder} bean: a
 * top-level {@code ChatClient.Builder} bean would trip that {@code @ConditionalOnMissingBean} and
 * back off the autoconfig, routing every client (including the Sonnet answer path) to Haiku.
 *
 * <p>Gated to the {@code eval} profile (ADR-018: the harness is inert in serving) — only the
 * {@code @Tag("eval")} boot activates it, so prod/smoke boots never instantiate the judges.
 *
 * <p>The reference-based correctness judge is bespoke (Day-10 D1, {@link AnswerCorrectnessJudge}) —
 * the stock {@code EvaluationRequest} has no reference/golden slot, so it cannot be an {@code
 * Evaluator}.
 */
@Configuration
@Profile("eval")
class EvalEvaluatorsConfig {

    @Bean
    FactCheckingEvaluator factCheckingEvaluator(ChatClient.Builder builder) {
        return FactCheckingEvaluator.builder(haikuChecker(builder)).build();
    }

    @Bean
    RelevancyEvaluator relevancyEvaluator(ChatClient.Builder builder) {
        return RelevancyEvaluator.builder().chatClientBuilder(haikuChecker(builder)).build();
    }

    @Bean
    AnswerCorrectnessJudge answerCorrectnessJudge(
            ChatClient.Builder builder,
            @Value("classpath:prompts/answer-correctness-judge.md") Resource promptResource) {
        return new AnswerCorrectnessJudge(haikuChecker(builder).build(), promptResource);
    }

    /**
     * Pins a fresh auto-configured builder to the Haiku checker model. Built through {@link
     * AnthropicChatOptions} (exactly as the classifier bean does) so Anthropic's required {@code
     * max_tokens} default survives the options merge — a generic {@code DefaultChatOptions} would
     * null it.
     */
    private static ChatClient.Builder haikuChecker(ChatClient.Builder builder) {
        return builder.defaultOptions(AnthropicChatOptions.builder().model(LlmModels.HAIKU));
    }
}
