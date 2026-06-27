package com.devrag.ingestion.chunk;

import com.devrag.ingestion.RawCorpusDocument;
import com.devrag.ingestion.internal.IngestMetrics;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Profile({"produce", "consume"})
public class Chunker {

    /**
     * Upper bound for {@code ingest.chunk-size}: the largest known embedding window (OpenAI 8191).
     */
    private static final int MAX_EMBED_WINDOW = 8192;

    /**
     * Metadata key holding a content fingerprint of the chunk text (#8). The point id stays stable
     * ({@code filePath:chunkIndex}), so a re-ingest UPSERTS onto the same point (no orphan); the
     * fingerprint lets the writer detect an edited chunk and refresh it instead of skipping it.
     */
    public static final String CONTENT_HASH_KEY = "content_hash";

    private final TokenTextSplitter splitter;
    private final IngestMetrics metrics;

    /**
     * Chunk size is embedding-model-bound, not a universal constant: {@code 800} suits OpenAI
     * (8191-token window), but all-minilm-L6 caps at ~256 tokens and rejects larger inputs (Ollama
     * returns HTTP 400 → the whole doc is skipped). The {@code local}/Ollama profile overrides this
     * to ~220. Same calibration class as {@code app.rag.similarity-threshold} (CLAUDE.md §12).
     *
     * <p>Fail-fast guard (mirrors {@code EmbedDimGuard}): a chunk size outside {@code [1,
     * MAX_EMBED_WINDOW]} cannot fit any embedding window, so boot fails loudly rather than silently
     * producing oversized chunks the model rejects.
     */
    public Chunker(@Value("${ingest.chunk-size:800}") int chunkSize, IngestMetrics metrics) {
        if (chunkSize < 1 || chunkSize > MAX_EMBED_WINDOW) {
            throw new IllegalStateException(
                    "ingest.chunk-size="
                            + chunkSize
                            + " is outside [1, "
                            + MAX_EMBED_WINDOW
                            + "] — it must fit the embedding model's token window (OpenAI 8191,"
                            + " all-minilm ~256)");
        }
        log.info("Chunker chunk-size={} tokens", chunkSize);
        this.metrics = metrics;
        this.splitter =
                TokenTextSplitter.builder()
                        .withChunkSize(chunkSize)
                        .withMinChunkSizeChars(100)
                        .withMinChunkLengthToEmbed(5)
                        .withMaxNumChunks(10000)
                        .withKeepSeparator(true)
                        .build();
    }

    /**
     * Splits a raw corpus document into Spring AI Documents. Each Document gets a deterministic
     * UUID id (type-3, MD5-based) from "filePath:chunkIndex" — the Qdrant point ID for idempotent
     * re-runs.
     *
     * <p>Source-level metadata (file_path, source, title, quarkus_ref, sensitivity) rides in from
     * the {@link RawCorpusDocument} and is propagated to every chunk by the splitter; this method
     * additionally stamps per-chunk chunk_id + chunk_index.
     */
    public List<Document> chunk(RawCorpusDocument doc) {
        var filePath = String.valueOf(doc.metadata().get("file_path"));

        if (doc.text().isBlank()) {
            log.debug("Skipping blank doc: {}", filePath);
            return List.of();
        }

        var seed = new Document(doc.text(), new HashMap<>(doc.metadata()));
        var raw = splitter.apply(List.of(seed));

        var result = new ArrayList<Document>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            var chunkId = deterministicUuid(filePath + ":" + i);
            var text = raw.get(i).getText();
            if (text == null) {
                continue; // splitter shouldn't emit null text, but keep the writer's input non-null
            }
            var meta = new HashMap<String, Object>(raw.get(i).getMetadata());
            meta.put("chunk_id", chunkId);
            meta.put("chunk_index", i);
            // Content fingerprint (MD5 via the same helper): unchanged text → same hash → skip;
            // edited text → new hash → re-embed + upsert onto the stable point id (#8).
            meta.put(CONTENT_HASH_KEY, deterministicUuid(text));
            result.add(new Document(chunkId, text, meta));
        }

        metrics.chunksParsed(result.size());
        log.debug("Chunked {}: {} chunks", filePath, result.size());
        return result;
    }

    static String deterministicUuid(String input) {
        return UUID.nameUUIDFromBytes(input.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
