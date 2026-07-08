package com.devrag.agent.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.core.io.Resource;

/**
 * Loads a classpath prompt template and substitutes the structured-output schema. {@code
 * String.replace} (not {@code PromptTemplate}) because the schema text contains literal brace
 * characters that {@code PromptTemplate} would misparse.
 */
public final class Prompts {

    private Prompts() {}

    /** Prompt text with {@code {format}} replaced by the converter's JSON-schema instruction. */
    public static String render(Resource resource, BeanOutputConverter<?> converter) {
        return render(resource, converter.getFormat());
    }

    /** Prompt text with {@code {format}} replaced by a caller-supplied schema string. */
    public static String render(Resource resource, String format) {
        return load(resource).replace("{format}", format);
    }

    /** Raw prompt text (UTF-8); throws {@link IllegalStateException} if unreadable. */
    public static String load(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load " + resource.getFilename(), e);
        }
    }
}
