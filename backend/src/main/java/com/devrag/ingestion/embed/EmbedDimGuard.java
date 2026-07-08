package com.devrag.ingestion.embed;

import com.devrag.common.CollectionNaming;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Asserts that the EmbeddingModel dimension matches the configured Qdrant collection dimension
 * (invariant 11). Active only when ingestion profiles are loaded so it doesn't fire in tests or
 * pure-API contexts where Ollama/OpenAI may not be reachable. Set ingest.embed-guard.enabled=false
 * to skip when intentionally running with a bad/missing API key (e.g. DLT testing).
 */
@Slf4j
@Component
@Profile({"produce", "consume"})
@ConditionalOnProperty(
        name = "ingest.embed-guard.enabled",
        havingValue = "true",
        matchIfMissing = true)
public class EmbedDimGuard {

    private final EmbeddingModel embeddingModel;
    private final String collectionName;

    public EmbedDimGuard(
            EmbeddingModel embeddingModel,
            @Value("${spring.ai.vectorstore.qdrant.collection-name:devrag}")
                    String collectionName) {
        this.embeddingModel = embeddingModel;
        this.collectionName = collectionName;
    }

    @PostConstruct
    void guard() {
        int dim = embeddingModel.dimensions();
        // Collection name encodes dim by convention (devrag_bge_384, devrag_oai_1536); hybrid
        // collections append CollectionNaming.HYBRID_SUFFIX after the dim (devrag_drama_1024_h).
        var base =
                collectionName.endsWith(CollectionNaming.HYBRID_SUFFIX)
                        ? collectionName.substring(
                                0,
                                collectionName.length() - CollectionNaming.HYBRID_SUFFIX.length())
                        : collectionName;
        if (base.endsWith("_" + dim)) {
            log.info("EmbedDimGuard OK: model={}d collection={}", dim, collectionName);
            return;
        }
        throw new IllegalStateException(
                String.format(
                        "EmbedDimGuard FAILED: model reports %d dimensions but collection '%s'"
                                + " suggests a different size. Check"
                                + " spring.ai.vectorstore.qdrant.collection-name and the active"
                                + " embedding profile.",
                        dim, collectionName));
    }
}
