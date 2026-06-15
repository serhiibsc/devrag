package com.devrag.agent.internal;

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

    /**
     * Multi-hop wrapper is {@code @Primary} so RAA consumes it; it delegates to {@code
     * innerRetriever}.
     */
    @Bean
    @Primary
    DocumentRetriever multiQueryDocumentRetriever(
            @Qualifier("innerRetriever") DocumentRetriever inner,
            ExecutorService multihopExecutor,
            RrfFuser fuser,
            MultihopProperties props,
            MeterRegistry meterRegistry) {
        return new MultiQueryDocumentRetriever(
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
    RetrievalAugmentationAdvisor ragAdvisor(DocumentRetriever documentRetriever) {
        return RetrievalAugmentationAdvisor.builder()
                .documentRetriever(documentRetriever)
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
