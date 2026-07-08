package com.devrag.common.sparse;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;
import java.util.TreeMap;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;

/**
 * Stateless BM25-style sparse encoder: {@code text → {tokenHash(u32) → termFrequency}}. The
 * document-frequency (IDF) half of BM25 is applied <em>server-side</em> by Qdrant's {@code
 * Modifier.Idf} on the sparse vector ({@link HybridSchema}), so the client emits raw term
 * frequencies only — no corpus statistics, no two-pass ingest, no model download.
 *
 * <p><b>Determinism contract (ADR-017 D3):</b> ingest and query MUST tokenize and hash
 * byte-identically — any divergence silently zeroes the sparse arm's contribution (the query's
 * token ids simply stop matching the stored ids, with no error). Everything here is pinned: {@code
 * Locale.ROOT} lower-casing, the Unicode letter/digit token pattern, UTF-8 bytes, and FNV-1a
 * 32-bit. {@code SparseVectorEncoderTest} locks known token → known hash; do not change any of
 * these without re-ingesting every hybrid collection.
 */
@UtilityClass
public class SparseVectorEncoder {

    /** Tokens are maximal runs of Unicode letters/digits; everything else separates. */
    private static final Pattern NON_TOKEN = Pattern.compile("[^\\p{L}\\p{Nd}]+");

    private static final int FNV_OFFSET_BASIS = 0x811C9DC5;
    private static final int FNV_PRIME = 0x01000193;

    public static SparseVector encode(String text) {
        // TreeMap over unsigned ints → indices come out sorted+unique; a hash collision (two
        // tokens, one id) just sums their frequencies, which is the standard bag-of-words merge.
        var termFrequencies = new TreeMap<Integer, Integer>(Integer::compareUnsigned);
        for (var token : NON_TOKEN.split(text.toLowerCase(Locale.ROOT))) {
            if (token.isEmpty()) {
                continue;
            }
            termFrequencies.merge(tokenHash(token), 1, (a, b) -> a + b);
        }
        var indices = new ArrayList<Integer>(termFrequencies.size());
        var values = new ArrayList<Float>(termFrequencies.size());
        termFrequencies.forEach(
                (index, tf) -> {
                    indices.add(index);
                    values.add(tf.floatValue());
                });
        return new SparseVector(indices, values);
    }

    /** FNV-1a 32-bit over the token's UTF-8 bytes — the u32 sparse index. */
    static int tokenHash(String token) {
        int hash = FNV_OFFSET_BASIS;
        for (byte b : token.getBytes(StandardCharsets.UTF_8)) {
            hash ^= b & 0xFF;
            hash *= FNV_PRIME;
        }
        return hash;
    }
}
