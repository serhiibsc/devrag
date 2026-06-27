package com.devrag.agent.internal.routing;

import com.devrag.agent.internal.MultihopProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * Decomposes a query into 1–4 self-contained sub-queries via a Haiku call. Pure function of the
 * input — reuses the {@code @Qualifier("classifier")} bean (same class of cheap pre-retrieval call
 * as the router, ADR-014 D6.3). Degrades to a single-element list of the original query (→
 * multi-hop bypasses) on over-cap truncation, parse failure, or empty output; never throws.
 */
@Slf4j
@Service
class QueryDecomposer {

    private static final BeanOutputConverter<Decomposition> CONVERTER =
            new BeanOutputConverter<>(Decomposition.class);
    private static final String FAIL_SAFE_RATIONALE = "fail-safe-decomposer-error";

    private final ChatClient classifierClient;
    private final String systemPrompt;
    private final int maxSubQueries;

    QueryDecomposer(
            @Qualifier("classifier") ChatClient classifierClient,
            @Value("classpath:prompts/decompose.md") Resource promptResource,
            MultihopProperties props) {
        this.classifierClient = classifierClient;
        // Render the static part of the prompt once, substituting the structured-output schema.
        // String.replace (not PromptTemplate) for the same reason as QueryClassifier: the schema
        // contains literal `{` / `}` characters that PromptTemplate would misparse.
        this.systemPrompt = load(promptResource).replace("{format}", CONVERTER.getFormat());
        this.maxSubQueries = props.maxSubQueries();
    }

    Decomposition decompose(String query) {
        Decomposition decomposition;
        try {
            String raw =
                    java.util.Objects.requireNonNullElse(
                            classifierClient
                                    .prompt()
                                    .system(systemPrompt)
                                    .user(query)
                                    .call()
                                    .content(),
                            "");
            decomposition = CONVERTER.convert(raw);
        } catch (RuntimeException e) {
            // Don't propagate — a decomposer blip should never break the request. Log + fail safe.
            log.warn("decompose-failed query='{}' err={}", query, e.getMessage());
            return new Decomposition(List.of(query), FAIL_SAFE_RATIONALE);
        }

        List<String> subQueries = decomposition.subQueries();
        if (subQueries.isEmpty()) {
            // Degenerate LLM output (empty list). Treat like a fail-safe single-query request.
            log.warn("decompose-empty query='{}'; falling back to single-query", query);
            return new Decomposition(List.of(query), FAIL_SAFE_RATIONALE);
        }

        if (subQueries.size() > maxSubQueries) {
            log.warn(
                    "decompose-over-cap query='{}' got={} cap={}; truncating",
                    query,
                    subQueries.size(),
                    maxSubQueries);
            // stream().limit().toList() materialises a fresh list — a subList view does not
            // survive the record's defensive List.copyOf on some JDK list implementations.
            return new Decomposition(
                    subQueries.stream().limit(maxSubQueries).toList(), decomposition.rationale());
        }

        log.debug(
                "decompose query='{}' subQueries={} rationale='{}'",
                query,
                subQueries.size(),
                decomposition.rationale());
        return decomposition;
    }

    private static String load(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load " + resource.getFilename(), e);
        }
    }
}
