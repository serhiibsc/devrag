package com.devrag.ingestion.chunk;

import com.devrag.ingestion.RawCorpusDocument;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Profile({"produce", "consume"})
public class Chunker {

    // 800 tokens per chunk, 100-char minimum, skip < 5 chars, unbounded count, keep separators
    private static final TokenTextSplitter SPLITTER =
            TokenTextSplitter.builder()
                    .withChunkSize(800)
                    .withMinChunkSizeChars(100)
                    .withMinChunkLengthToEmbed(5)
                    .withMaxNumChunks(10000)
                    .withKeepSeparator(true)
                    .build();

    /**
     * Splits a raw corpus document into Spring AI Documents. Each Document gets a deterministic UUID
     * id (type-3, MD5-based) from "filePath:chunkIndex" — the Qdrant point ID for idempotent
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
        var raw = SPLITTER.apply(List.of(seed));

        var result = new ArrayList<Document>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            var chunkId = deterministicUuid(filePath + ":" + i);
            var meta = new HashMap<String, Object>(raw.get(i).getMetadata());
            meta.put("chunk_id", chunkId);
            meta.put("chunk_index", i);
            result.add(new Document(chunkId, raw.get(i).getText(), meta));
        }

        log.debug("Chunked {}: {} chunks", filePath, result.size());
        return result;
    }

    static String deterministicUuid(String input) {
        return UUID.nameUUIDFromBytes(input.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
