package com.devrag.agent.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;

/**
 * Reciprocal Rank Fusion (ADR-014 D6.6): merges ranked {@link Document} lists into one ranking,
 * deduped by {@code Document.id}. Fused score is {@code Σ 1/(k + rank_i)} over each list the doc
 * appears in (1-based rank), so docs in more lists / higher up win. {@code k} (default 60) damps
 * top ranks; smaller {@code k} sharpens rank-1's influence.
 *
 * <p>Score policy: {@code Document.score} stays the original similarity (Day-5 logging depends on
 * it); the fused score goes to {@code metadata.rrf_score} on a fresh {@link Document}. Inputs are
 * never mutated.
 */
@Component
class RrfFuser {

    static final String RRF_SCORE_METADATA_KEY = "rrf_score";

    List<Document> fuse(List<List<Document>> rankedLists, int k, int cap) {
        if (rankedLists == null || cap <= 0) {
            return List.of();
        }

        // Accumulate RRF score per document id, keeping the first-seen Document instance as the
        // representative. LinkedHashMap preserves first-encounter order for stable tie-breaking.
        Map<String, Accumulator> byId = new LinkedHashMap<>();
        for (List<Document> list : rankedLists) {
            if (list == null) {
                continue;
            }
            int rank = 1;
            for (Document doc : list) {
                double contribution = 1.0 / (k + rank);
                byId.computeIfAbsent(doc.getId(), id -> new Accumulator(doc)).score += contribution;
                rank++;
            }
        }

        // Sort by fused score desc; LinkedHashMap iteration order breaks ties deterministically
        // (first-encountered document wins), which a stable sort preserves.
        List<Accumulator> ranked = new ArrayList<>(byId.values());
        ranked.sort(Comparator.comparingDouble((Accumulator a) -> a.score).reversed());

        List<Document> fused = new ArrayList<>(Math.min(cap, ranked.size()));
        for (int i = 0; i < ranked.size() && i < cap; i++) {
            Accumulator acc = ranked.get(i);
            Document src = acc.doc;
            // Copy the metadata into a fresh map before adding rrf_score — Document.mutate() shares
            // the original metadata reference, so writing through it would leak into the input doc.
            // Document.score is left as the original similarity score (ADR-014 score policy).
            Map<String, Object> metadata = new LinkedHashMap<>(src.getMetadata());
            metadata.put(RRF_SCORE_METADATA_KEY, acc.score);
            fused.add(
                    Document.builder()
                            .id(src.getId())
                            .text(src.getText())
                            .metadata(metadata)
                            .score(src.getScore())
                            .build());
        }
        return fused;
    }

    /** Mutable per-document RRF accumulator. */
    private static final class Accumulator {
        private final Document doc;
        private double score;

        Accumulator(Document doc) {
            this.doc = doc;
        }
    }
}
