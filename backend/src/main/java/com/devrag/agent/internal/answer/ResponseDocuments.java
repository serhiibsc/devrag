package com.devrag.agent.internal.answer;

import com.devrag.agent.CorpusKeys;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;

/**
 * Reads the retrieved documents (and their corpus stamps) off a finish-reason {@link ChatResponse}:
 * RAA writes the grounding documents into response metadata under {@code DOCUMENT_CONTEXT}, and
 * only onto the finish-reason emission. Shared by the sync ({@code RagService}) and streaming
 * ({@code SseAnswerStreamer}) paths so both read them identically.
 */
public final class ResponseDocuments {

    private ResponseDocuments() {}

    public static List<Document> of(@Nullable ChatResponse response) {
        if (response == null) {
            return List.of();
        }
        Object docs =
                response.getMetadata()
                        .getOrDefault(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT, List.of());
        return docs instanceof List<?> list
                ? list.stream().map(Document.class::cast).toList()
                : List.of();
    }

    /**
     * The distinct corpora that returned grounding chunks, from each document's {@link
     * CorpusKeys#DOC_CORPUS} stamp — the auto-mode "Sources" chip.
     */
    public static List<String> distinctCorpora(List<Document> documents) {
        return documents.stream()
                .map(d -> d.getMetadata().get(CorpusKeys.DOC_CORPUS))
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .distinct()
                .toList();
    }
}
