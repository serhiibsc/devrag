package com.devrag.agent.internal.routing;

import com.devrag.agent.internal.Prompts;
import com.devrag.retrieval.FilterSpec;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * Infers a drama metadata {@link FilterSpec} (speaker / act / scene) from the natural-language
 * query via a Haiku call — replacing the manual UI speaker dropdown so the filter travels with the
 * question and is re-inferred per turn. Mirrors {@link CorpusRouter}: structured output, prompt
 * rendered once, never throws — a parse failure or no named speaker yields {@link
 * FilterSpec#none()} (no constraint, so retrieval is never starved by a bad extraction).
 */
@Slf4j
@Service
public class FilterExtractor {

    private static final BeanOutputConverter<FilterDecision> CONVERTER =
            new BeanOutputConverter<>(FilterDecision.class);

    private final ChatClient classifierClient;
    private final String systemPrompt;

    FilterExtractor(
            @Qualifier("classifier") ChatClient classifierClient,
            @Value("classpath:prompts/filter-extractor.md") Resource promptResource) {
        this.classifierClient = classifierClient;
        this.systemPrompt = Prompts.render(promptResource, CONVERTER);
    }

    /** The inferred filter, or {@link FilterSpec#none()} on a parse failure / no named speaker. */
    public FilterSpec extract(String query) {
        var raw =
                Objects.requireNonNullElse(
                        classifierClient.prompt().system(systemPrompt).user(query).call().content(),
                        "");
        FilterDecision decision;
        try {
            decision = CONVERTER.convert(raw);
        } catch (RuntimeException e) {
            log.warn(
                    "filter-extract-parse-failed query='{}' err={}; no filter",
                    query,
                    e.getMessage());
            return FilterSpec.none();
        }
        var spec =
                new FilterSpec(
                        upperAll(decision.characters()),
                        blankToNull(decision.act()),
                        blankToNull(decision.scene()),
                        null,
                        // play is a title-case play title (e.g. "Macbeth"), matching the ingested
                        // value verbatim — must NOT go through upperAll like the speaker names.
                        blankToNull(decision.play()));
        log.debug(
                "filter-extract characters={} act={} scene={} play={} confidence={} rationale='{}'",
                spec.characters(),
                spec.act(),
                spec.scene(),
                spec.play(),
                decision.confidence(),
                decision.rationale());
        return spec;
    }

    /** UPPERCASE, de-blanked, de-duplicated speaker names; {@code null}/empty → an empty list. */
    private static List<String> upperAll(@Nullable List<String> names) {
        if (names == null) {
            return List.of();
        }
        return names.stream()
                .filter(n -> n != null && !n.isBlank())
                .map(n -> n.strip().toUpperCase(Locale.ROOT))
                .distinct()
                .toList();
    }

    private static @Nullable String blankToNull(@Nullable String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
