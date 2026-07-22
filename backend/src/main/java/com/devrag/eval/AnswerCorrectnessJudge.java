package com.devrag.eval;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.core.io.Resource;

/**
 * Reference-based answer-correctness judge — <strong>deliberately NOT a Spring AI {@link
 * org.springframework.ai.evaluation.Evaluator}</strong>: the stock {@code EvaluationRequest}
 * carries only {@code (userText, contextDocs, response)}, with no slot for a golden answer. The
 * stock faithfulness/relevance evaluators check the answer against the retrieved context; this one
 * checks it against the curated <em>goldenAnswer</em>.
 *
 * <p>Asks the Haiku checker for a bare {@code YES}/{@code NO} (semantic agreement — phrasing may
 * differ, a factual disagreement fails), mapped to the same binary {@link Verdict} shape the stock
 * evaluators reduce to, so the harness treats all three uniformly.
 *
 * <p>The {@code (question, goldenAnswer, answer)} triple is a verbatim user message (no {@code
 * .param()}), so literal {@code {}} / {@code ${...}} in an answer isn't treated as a template.
 */
public class AnswerCorrectnessJudge {

    /** Binary outcome: {@code pass} plus a {@code score} of {@code 1.0} (pass) or {@code 0.0}. */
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
        var reply = haiku.prompt().system(systemPrompt).user(userMessage).call().content();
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
