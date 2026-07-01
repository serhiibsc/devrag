package com.devrag.agent.internal;

import com.devrag.agent.internal.retrieval.MultiHopRetriever;
import com.devrag.agent.internal.retrieval.RrfFuser;
import com.devrag.agent.internal.routing.RetrievalQueryTransformer;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.stream.IntStream;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.generation.augmentation.ContextualQueryAugmenter;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

@Configuration
class RagConfiguration {

    private static final String DELIMITER = "\n\n---\n\n";

    @Bean
    @Primary
    DocumentRetriever multiHopRetriever(
            @Qualifier("innerRetriever") DocumentRetriever inner,
            ExecutorService multihopExecutor,
            RrfFuser fuser,
            MultihopProperties props,
            MeterRegistry meterRegistry) {
        return new MultiHopRetriever(
                inner,
                multihopExecutor,
                props.rrfK(),
                props.postFusionCap(),
                props.perSubTopK(),
                fuser,
                meterRegistry);
    }

    /**
     * RAA: retrieve via the primary {@link DocumentRetriever}, augment with a numbered context
     * block. {@code allowEmptyContext=true} lets the LLM answer "not covered" rather than
     * short-circuiting.
     */
    @Bean
    RetrievalAugmentationAdvisor ragAdvisor(
            DocumentRetriever documentRetriever,
            RetrievalQueryTransformer retrievalQueryTransformer) {
        return RetrievalAugmentationAdvisor.builder()
                .documentRetriever(documentRetriever)
                // Redirect retrieval to the contextualizer's standalone rewrite when present, so
                // the
                // prompt's user message can stay the verbatim follow-up (verbatim-memory decouple).
                .queryTransformers(retrievalQueryTransformer)
                .queryAugmenter(
                        ContextualQueryAugmenter.builder()
                                .allowEmptyContext(true)
                                .documentFormatter(this::formatDocuments)
                                .build())
                .build();
    }

    /**
     * Numbered context block. The 1-based {@code [n]} prefix is what the LLM echoes in {@code
     * citedSourceIndices}; {@code CitationHydrator} maps {@code n} back to {@code docs.get(n-1)}.
     */
    private String formatDocuments(List<Document> docs) {
        return IntStream.range(0, docs.size())
                .mapToObj(i -> "[" + (i + 1) + "] " + docs.get(i).getText())
                .reduce((a, b) -> a + DELIMITER + b)
                .orElse("");
    }
}
