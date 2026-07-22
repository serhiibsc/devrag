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
 * Answer-quality evaluators — the two <em>stock</em> Spring AI {@code Evaluator}s, both on the
 * Haiku checker ({@link LlmModels#HAIKU}) so judging never contends with the Sonnet answer model:
 *
 * <ul>
 *   <li>{@link FactCheckingEvaluator} — faithfulness: is the answer supported by the retrieved
 *       context?
 *   <li>{@link RelevancyEvaluator} — relevance: is the response in line with that context?
 * </ul>
 *
 * <p>Each {@code @Bean} gets its own fresh prototype-scoped {@code ChatClient.Builder}, pinned to
 * Haiku. We deliberately do NOT expose a top-level {@code ChatClient.Builder} bean — it would trip
 * Spring AI's {@code @ConditionalOnMissingBean} and route every client (incl. the Sonnet answer
 * path) to Haiku.
 *
 * <p>Gated to the {@code eval} profile (inert in serving). The reference-based correctness judge is
 * bespoke ({@link AnswerCorrectnessJudge}) — the stock request has no golden-answer slot.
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
     * Pins a fresh builder to the Haiku model via {@link AnthropicChatOptions} (as the classifier
     * bean does) so Anthropic's required {@code max_tokens} default survives the options merge — a
     * generic {@code DefaultChatOptions} would null it.
     */
    private static ChatClient.Builder haikuChecker(ChatClient.Builder builder) {
        return builder.defaultOptions(AnthropicChatOptions.builder().model(LlmModels.HAIKU));
    }
}
