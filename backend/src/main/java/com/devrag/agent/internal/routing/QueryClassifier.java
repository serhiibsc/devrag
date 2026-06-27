package com.devrag.agent.internal.routing;

import com.devrag.agent.internal.routing.RoutingDecision.Label;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * Classifies a query {@link Label#BROAD} or {@link Label#SPECIFIC} via a Haiku call (the
 * {@code @Qualifier("classifier")} bean). On parse failure, fails safe to {@code SPECIFIC} with
 * {@code confidence=0.0} (the advisor then uses the default topK); never throws.
 */
@Slf4j
@Service
class QueryClassifier {

    private static final BeanOutputConverter<RoutingDecision> CONVERTER =
            new BeanOutputConverter<>(RoutingDecision.class);
    private static final String PARSE_FAILED_RATIONALE =
            "router-classify-parse-failed; fail-safe default";

    private final ChatClient classifierClient;
    private final String systemPrompt;

    QueryClassifier(
            @Qualifier("classifier") ChatClient classifierClient,
            @Value("classpath:prompts/router-classifier.md") Resource promptResource) {
        this.classifierClient = classifierClient;
        // Render the static part of the prompt once, substituting the structured-output schema.
        // String.replace (not PromptTemplate) for the same reason as RagService: the schema
        // contains literal `{` / `}` characters that PromptTemplate would misparse.
        this.systemPrompt = load(promptResource).replace("{format}", CONVERTER.getFormat());
    }

    RoutingDecision classify(String query) {
        String raw =
                java.util.Objects.requireNonNullElse(
                        classifierClient.prompt().system(systemPrompt).user(query).call().content(),
                        "");
        try {
            return CONVERTER.convert(raw);
        } catch (RuntimeException e) {
            // Don't propagate — a classifier blip should never break the request. Log + fail safe.
            log.warn(
                    "router-classify-parse-failed query='{}' raw='{}' err={}",
                    query,
                    raw,
                    e.getMessage());
            return new RoutingDecision(Label.SPECIFIC, 0.0, PARSE_FAILED_RATIONALE);
        }
    }

    private static String load(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load " + resource.getFilename(), e);
        }
    }
}
