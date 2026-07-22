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
 * Asserts the EmbeddingModel dimension matches the Qdrant collection dimension (encoded in its
 * name). Ingestion-profile-gated so it doesn't fire where the embedding backend is unreachable; set
 * {@code ingest.embed-guard.enabled=false} to skip (e.g. DLT testing with a bad key).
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
        // Collection name encodes dim (devrag_bge_384); hybrid appends HYBRID_SUFFIX
        // (devrag_drama_1024_h).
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
