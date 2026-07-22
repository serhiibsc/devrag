package com.devrag.ingestion.chunk;

import com.devrag.ingestion.RawCorpusDocument;
import com.devrag.ingestion.internal.IngestMetrics;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

    /** Largest embedding window (OpenAI 8191) — the {@code ingest.chunk-size} ceiling. */
    private static final int MAX_EMBED_WINDOW = 8192;

    /** Splitter min chunk size in chars — avoids slivers. */
    private static final int MIN_CHUNK_SIZE_CHARS = 100;

    /** Splitter: drop a trailing fragment shorter than this. */
    private static final int MIN_CHUNK_LENGTH_TO_EMBED = 5;

    /** Splitter safety cap on chunks per document. */
    private static final int MAX_CHUNKS_PER_DOC = 10_000;

    /** Chunk-text fingerprint: lets the writer refresh an edited chunk on its stable point id. */
    public static final String CONTENT_HASH_KEY = "content_hash";

    private final TokenTextSplitter splitter;
    private final IngestMetrics metrics;

    /**
     * Chunk size is embedding-model-bound: {@code 800} suits OpenAI (8191-token window), but
     * all-minilm-L6 caps at ~256 and rejects larger inputs (Ollama returns HTTP 400, skipping the
     * doc) — the {@code local}/Ollama profile overrides it to ~220. Boot fails fast outside {@code
     * [1, MAX_EMBED_WINDOW]}.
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
                        .withMinChunkSizeChars(MIN_CHUNK_SIZE_CHARS)
                        .withMinChunkLengthToEmbed(MIN_CHUNK_LENGTH_TO_EMBED)
                        .withMaxNumChunks(MAX_CHUNKS_PER_DOC)
                        .withKeepSeparator(true)
                        .build();
    }

    /**
     * Splits a document into deterministically-id'd {@link Document} chunks — section-aware when
     * {@link RawCorpusDocument#sections() sections} are present, else whole-text.
     */
    public List<Document> chunk(RawCorpusDocument doc) {
        var filePath = String.valueOf(doc.metadata().get("file_path"));
        if (doc.text().isBlank()) {
            log.debug("Skipping blank doc: {}", filePath);
            return List.of();
        }
        var result =
                doc.sections().isEmpty() ? chunkFlat(doc, filePath) : chunkSectioned(doc, filePath);
        metrics.chunksParsed(result.size());
        log.debug("Chunked {}: {} chunks", filePath, result.size());
        return result;
    }

    /** Whole-text chunking (flat corpora): {@code chunk_index} runs 0..n over the doc. */
    private List<Document> chunkFlat(RawCorpusDocument doc, String filePath) {
        var seed = new Document(doc.text(), new HashMap<>(doc.metadata()));
        var raw = splitter.apply(List.of(seed));
        var result = new ArrayList<Document>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            var text = raw.get(i).getText();
            if (text == null) {
                continue;
            }
            result.add(stamp(text, raw.get(i).getMetadata(), filePath, i));
        }
        return result;
    }

    /**
     * Splits each section independently (section boundaries become chunk boundaries) under one
     * file-global {@code chunk_index}. Anchored sections override {@code source} → {@code
     * source#<anchor>}; the preamble keeps the bare file URL.
     */
    private List<Document> chunkSectioned(RawCorpusDocument doc, String filePath) {
        var baseSource = String.valueOf(doc.metadata().getOrDefault("source", ""));
        var result = new ArrayList<Document>();
        int index = 0;
        for (var section : doc.sections()) {
            if (section.text().isBlank()) {
                continue;
            }
            var meta = new HashMap<String, Object>(doc.metadata());
            if (!section.anchor().isEmpty()) {
                meta.put("source", baseSource + "#" + section.anchor());
                meta.put("section_anchor", section.anchor());
            }
            var seed = new Document(section.text(), meta);
            for (var raw : splitter.apply(List.of(seed))) {
                var text = raw.getText();
                if (text == null) {
                    continue;
                }
                result.add(stamp(text, raw.getMetadata(), filePath, index++));
            }
        }
        return result;
    }

    /** Stamps the deterministic id, {@code chunk_index}, and content fingerprint onto a chunk. */
    private Document stamp(String text, Map<String, Object> rawMeta, String filePath, int index) {
        var chunkId = deterministicUuid(filePath + ":" + index);
        var meta = new HashMap<>(rawMeta);
        meta.put("chunk_id", chunkId);
        meta.put("chunk_index", index);
        meta.put(CONTENT_HASH_KEY, deterministicUuid(text));
        return new Document(chunkId, text, meta);
    }

    /** Type-3 (MD5) UUID — deterministic so re-ingest UPSERTS onto the same Qdrant point. */
    static String deterministicUuid(String input) {
        return UUID.nameUUIDFromBytes(input.getBytes(StandardCharsets.UTF_8)).toString();
    }
}
