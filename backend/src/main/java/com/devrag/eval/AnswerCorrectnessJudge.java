package com.devrag.eval;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.core.io.Resource;

/**
 * Reference-based answer-correctness judge (ADR-018, Day-10 D1) — <strong>bespoke, deliberately NOT
 * a Spring AI {@link org.springframework.ai.evaluation.Evaluator}</strong>. The stock {@code
 * EvaluationRequest} carries only {@code (userText, contextDocs, response)} — there is no slot for
 * a reference / golden answer, so a reference-grounded comparison cannot be expressed through that
 * contract. The faithfulness and relevance evaluators (which check the answer against the retrieved
 * <em>context</em>) are the stock {@link org.springframework.ai.evaluation.Evaluator}s; this one
 * checks the answer against the curated <em>goldenAnswer</em>.
 *
 * <p>Asks the Haiku checker whether the candidate answer is in semantic agreement with the
 * reference — phrasing may differ, but a factual disagreement fails. The reply is a bare {@code
 * YES}/{@code NO}, mapped to the same binary {@link Verdict}(pass, 1.0/0.0) shape the stock
 * evaluators collapse to (their {@code EvaluationResponse} is also pass + {@code score} 1/0), so
 * the harness can treat all three uniformly.
 *
 * <p>The {@code (question, goldenAnswer, answer)} triple is passed as a verbatim user message (no
 * {@code .param()}) — Spring AI only renders user text through {@code PromptTemplate} when user
 * params are present, so literal {@code {}} / {@code ${...}} in a Quarkus answer is safe. Same
 * reason {@link com.devrag.agent} passes raw queries via {@code .user(String)}.
 */
public class AnswerCorrectnessJudge {

    /**
     * Binary outcome mirroring what the stock evaluators' {@code EvaluationResponse} reduces to:
     * {@code pass} plus a {@code score} of {@code 1.0} (pass) or {@code 0.0} (fail).
     */
    public record Verdict(boolean pass, double score) {}

    private final ChatClient haiku;
    private final String systemPrompt;

    AnswerCorrectnessJudge(ChatClient haiku, Resource promptResource) {
        this.haiku = haiku;
        this.systemPrompt = load(promptResource);
    }

    /**
     * @param question the golden-set question
     * @param goldenAnswer the curated reference answer (source of truth)
     * @param answer the candidate answer produced by the RAG pipeline
     */
    public Verdict judge(String question, String goldenAnswer, String answer) {
        String userMessage =
                "Question:\n"
                        + question
                        + "\n\nReference answer:\n"
                        + goldenAnswer
                        + "\n\nCandidate answer:\n"
                        + answer;
        String reply = haiku.prompt().system(systemPrompt).user(userMessage).call().content();
        boolean pass = reply != null && reply.strip().toLowerCase(Locale.ROOT).startsWith("yes");
        return new Verdict(pass, pass ? 1.0 : 0.0);
    }

    private static String load(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load " + resource.getFilename(), e);
        }
    }
}
