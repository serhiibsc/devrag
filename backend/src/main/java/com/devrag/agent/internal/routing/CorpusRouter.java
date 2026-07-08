package com.devrag.agent.internal.routing;

import com.devrag.agent.internal.Prompts;
import com.devrag.common.CorpusIds;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * Maps a query to a corpus id via a Haiku call (the {@code @Qualifier("classifier")} bean) — the
 * "auto" mode of the corpus selector and the demo-able kernel of federated retrieval (ADR-017).
 * Mirrors {@link QueryClassifier}: structured output, prompt rendered once, never throws. Any parse
 * failure or an id outside {@link #ROUTABLE} fails safe to {@link CorpusIds#DEFAULT}.
 */
@Slf4j
@Service
class CorpusRouter {

    /** The corpora the router may choose; rendered into the prompt and validated against. */
    private static final List<String> ROUTABLE = List.of(CorpusIds.QUARKUS, CorpusIds.DRAMA);

    private static final BeanOutputConverter<CorpusDecision> CONVERTER =
            new BeanOutputConverter<>(CorpusDecision.class);

    private final ChatClient classifierClient;
    private final String systemPrompt;

    CorpusRouter(
            @Qualifier("classifier") ChatClient classifierClient,
            @Value("classpath:prompts/corpus-router.md") Resource promptResource) {
        this.classifierClient = classifierClient;
        this.systemPrompt =
                Prompts.load(promptResource)
                        .replace("{corpusIds}", renderIds())
                        .replace("{format}", CONVERTER.getFormat());
    }

    /** Routes to a corpus id; parse failure or an unknown id → {@link CorpusIds#DEFAULT}. */
    String route(String query) {
        var raw =
                Objects.requireNonNullElse(
                        classifierClient.prompt().system(systemPrompt).user(query).call().content(),
                        "");
        CorpusDecision decision;
        try {
            decision = CONVERTER.convert(raw);
        } catch (RuntimeException e) {
            log.warn(
                    "corpus-route-parse-failed query='{}' raw='{}' err={}; fail-safe DEFAULT",
                    query,
                    raw,
                    e.getMessage());
            return CorpusIds.DEFAULT;
        }
        var corpusId = decision.corpusId();
        if (!ROUTABLE.contains(corpusId)) {
            log.warn(
                    "corpus-route-unknown corpusId='{}' query='{}'; fail-safe DEFAULT",
                    corpusId,
                    query);
            return CorpusIds.DEFAULT;
        }
        log.debug(
                "corpus-route corpusId={} confidence={} rationale='{}'",
                corpusId,
                decision.confidence(),
                decision.rationale());
        return corpusId;
    }

    private static String renderIds() {
        return ROUTABLE.stream().map(id -> "\"" + id + "\"").collect(Collectors.joining(", "));
    }
}
