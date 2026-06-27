package com.devrag.agent.internal.answer;

import com.devrag.agent.internal.citation.LlmRagAnswer;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.stereotype.Component;

/**
 * Encapsulates the structured-output converter for the sync answer path. Exposes the JSON-schema
 * {@link #format()} that the system prompt substitutes into its {@code {format}} placeholder, and
 * {@link #parse(ChatResponse)} which degrades to raw text + a warning on malformed JSON. Injectable
 * (unlike the prior {@code private static final} converter), so it can be mocked in tests.
 */
@Slf4j
@Component
public class LlmAnswerParser {

    static final String PARSE_FAILED_WARNING = "structured-output-parse-failed";

    private final BeanOutputConverter<LlmRagAnswer> converter =
            new BeanOutputConverter<>(LlmRagAnswer.class);

    /**
     * The JSON-schema text substituted into the sync system prompt's {@code {format}} placeholder.
     */
    public String format() {
        return converter.getFormat();
    }

    /**
     * Parses the structured LLM output, degrading to the raw text + a warning on malformed JSON.
     */
    public ParsedAnswer parse(ChatResponse response) {
        var result = response.getResult();
        String raw =
                result == null
                        ? ""
                        : java.util.Objects.requireNonNullElse(result.getOutput().getText(), "");
        try {
            LlmRagAnswer answer = converter.convert(raw);
            return new ParsedAnswer(answer.answer(), answer.citedSourceIndices(), List.of());
        } catch (RuntimeException e) {
            log.warn("{}: {}", PARSE_FAILED_WARNING, e.getMessage());
            return new ParsedAnswer(raw, List.of(), List.of(PARSE_FAILED_WARNING));
        }
    }

    /** Parsed answer body + the 1-based cited source indices + any non-fatal warnings. */
    public record ParsedAnswer(
            String answer, List<Integer> citedSourceIndices, List<String> warnings) {}
}
