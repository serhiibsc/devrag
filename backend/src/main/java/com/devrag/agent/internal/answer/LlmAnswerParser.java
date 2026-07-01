package com.devrag.agent.internal.answer;

import com.devrag.agent.internal.citation.LlmRagAnswer;
import java.util.List;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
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
     *
     * <p>Recovery layer: the model occasionally prepends prose to the JSON envelope — most visibly
     * on refusals, where it emits {@code The provided sources do not cover this topic.
     * {"answer":…}}. The leading text isn't valid JSON so a plain convert fails, and without this
     * the raw envelope would leak into the answer. So on failure we retry against just the embedded
     * {@code {…}} object before giving up.
     */
    public ParsedAnswer parse(ChatResponse response) {
        var result = response.getResult();
        String raw =
                result == null ? "" : Objects.requireNonNullElse(result.getOutput().getText(), "");

        ParsedAnswer parsed = tryConvert(raw);
        if (parsed != null) {
            return parsed;
        }
        ParsedAnswer recovered = tryConvert(extractJsonObject(raw));
        if (recovered != null) {
            return recovered;
        }
        log.warn("{}: could not parse structured output from '{}'", PARSE_FAILED_WARNING, raw);
        return new ParsedAnswer(raw, List.of(), List.of(PARSE_FAILED_WARNING));
    }

    private @Nullable ParsedAnswer tryConvert(@Nullable String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            LlmRagAnswer answer = converter.convert(text);
            return new ParsedAnswer(answer.answer(), answer.citedSourceIndices(), List.of());
        } catch (RuntimeException _) {
            return null;
        }
    }

    /** The outermost {@code {…}} object in {@code text} (first brace to last), or null if none. */
    private static @Nullable String extractJsonObject(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        return start >= 0 && end > start ? text.substring(start, end + 1) : null;
    }

    /** Parsed answer body + the 1-based cited source indices + any non-fatal warnings. */
    public record ParsedAnswer(
            String answer, List<Integer> citedSourceIndices, List<String> warnings) {}
}
