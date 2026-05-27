package com.devrag.agent.internal;

import java.util.List;
import java.util.stream.IntStream;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.generation.augmentation.ContextualQueryAugmenter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class RagConfiguration {

    private static final String DELIMITER = "\n\n---\n\n";

    /**
     * RAA assembles the RAG pipeline: retrieves Documents via {@link
     * RetrievalServiceDocumentRetriever}, then augments the user message with a numbered context
     * block (see {@link #formatDocuments}). allowEmptyContext=true lets the LLM produce a graceful
     * "not covered" answer instead of RAA short-circuiting on empty retrieval.
     */
    @Bean
    RetrievalAugmentationAdvisor ragAdvisor(RetrievalServiceDocumentRetriever documentRetriever) {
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
     * Formats retrieved documents into a numbered context block. Each doc is prefixed with its
     * 1-based index ([1], [2], ...) — that prefix is what the LLM echoes in {@link
     * LlmRagAnswer}.citedSourceIndices and as inline [n] markers in the answer body, so citations
     * would be ambiguous without it. {@code CitationHydrator} maps index n back to {@code
     * docs.get(n - 1)}.
     */
    private String formatDocuments(List<Document> docs) {
        return IntStream.range(0, docs.size())
                .mapToObj(i -> "[" + (i + 1) + "] " + docs.get(i).getText())
                .reduce((a, b) -> a + DELIMITER + b)
                .orElse("");
    }
}
