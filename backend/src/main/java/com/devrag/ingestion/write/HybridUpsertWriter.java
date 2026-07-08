package com.devrag.ingestion.write;

import com.devrag.common.CollectionNaming;
import com.devrag.common.sparse.HybridSchema;
import com.devrag.common.sparse.PayloadCodec;
import com.devrag.common.sparse.SparseVector;
import com.devrag.common.sparse.SparseVectorEncoder;
import io.qdrant.client.PointIdFactory;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.ValueFactory;
import io.qdrant.client.VectorFactory;
import io.qdrant.client.VectorsFactory;
import io.qdrant.client.grpc.Points.PointStruct;
import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Hybrid (dense + sparse) upsert path behind the {@link VectorStoreWriter} facade — present only
 * when {@code ingest.hybrid.enabled=true}, so the bean's existence IS the mode switch. Spring AI's
 * {@code QdrantVectorStore} cannot write named/sparse vectors, hence the raw client here (the
 * documented invariant-9 exception, ADR-017 D3); payload parity with the Spring AI path is locked
 * by {@code PayloadCodec}. Dense input is {@code Document.getText()} — byte-identical to what
 * {@code VectorStore.add()} embeds — and the point id stays the chunk's deterministic UUID, so the
 * {@code content_hash} idempotence pre-check keeps working unchanged.
 */
@Slf4j
@Component
@Profile({"produce", "consume"})
@ConditionalOnProperty(name = "ingest.hybrid.enabled", havingValue = "true")
class HybridUpsertWriter {

    private final QdrantClient qdrantClient;
    private final EmbeddingModel embeddingModel;
    private final String collectionName;

    HybridUpsertWriter(
            QdrantClient qdrantClient,
            EmbeddingModel embeddingModel,
            @Value("${spring.ai.vectorstore.qdrant.collection-name:devrag}")
                    String collectionName) {
        this.qdrantClient = qdrantClient;
        this.embeddingModel = embeddingModel;
        this.collectionName = collectionName;
    }

    /**
     * Blue-green guard + schema bootstrap, before the first upsert. Hybrid ingest must target a
     * {@code _h} collection: live dense collections are never touched, and the retrieval side
     * derives {@code CollectionNaming.hybrid(corpus, dim)} — a hybrid write anywhere else would
     * simply never be served.
     */
    @PostConstruct
    void ensureSchema() {
        if (!collectionName.endsWith(CollectionNaming.HYBRID_SUFFIX)) {
            throw new IllegalStateException(
                    "ingest.hybrid.enabled=true but collection '"
                            + collectionName
                            + "' is not a hybrid ('"
                            + CollectionNaming.HYBRID_SUFFIX
                            + "') collection. Pass"
                            + " --spring.ai.vectorstore.qdrant.collection-name=devrag_<corpus>_<dim>"
                            + CollectionNaming.HYBRID_SUFFIX
                            + " (and --spring.ai.vectorstore.qdrant.initialize-schema=false).");
        }
        HybridSchema.ensure(qdrantClient, collectionName, embeddingModel.dimensions());
    }

    void write(List<Document> docs) {
        var points = docs.stream().map(this::toPoint).toList();
        try {
            qdrantClient.upsertAsync(collectionName, points).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during hybrid upsert", e);
        } catch (ExecutionException e) {
            // Unchecked so ChunkProcessor's Resilience4j retry re-enters write(), like the dense
            // path.
            throw new IllegalStateException(
                    "Hybrid upsert failed (collection " + collectionName + ")", e.getCause());
        }
    }

    private PointStruct toPoint(Document doc) {
        var text = Objects.requireNonNull(doc.getText(), "document text");
        return point(
                doc.getId(),
                text,
                doc.getMetadata(),
                embeddingModel.embed(text),
                SparseVectorEncoder.encode(text));
    }

    /**
     * One point: deterministic UUID id, named {dense, sparse} vectors, and the FULL Spring
     * AI-shaped payload (every metadata key + the {@code doc_content} text field).
     */
    static PointStruct point(
            String id,
            String text,
            Map<String, Object> metadata,
            float[] dense,
            SparseVector sparse) {
        var payload = PayloadCodec.toValueMap(metadata);
        payload.put(HybridSchema.CONTENT_FIELD, ValueFactory.value(text));
        var denseData = new ArrayList<Float>(dense.length);
        for (float component : dense) {
            denseData.add(component);
        }
        return PointStruct.newBuilder()
                .setId(PointIdFactory.id(UUID.fromString(id)))
                .setVectors(
                        VectorsFactory.namedVectors(
                                Map.of(
                                        HybridSchema.DENSE_VECTOR,
                                        VectorFactory.vector(denseData),
                                        HybridSchema.SPARSE_VECTOR,
                                        VectorFactory.vector(sparse.values(), sparse.indices()))))
                .putAllPayload(payload)
                .build();
    }
}
