package com.devrag.agent.internal.retrieval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;

/**
 * Reciprocal Rank Fusion: merges ranked {@link Document} lists into one ranking, deduped by {@code
 * Document.id}. Fused score is {@code Σ 1/(k + rank_i)} over each list the doc appears in (1-based
 * rank), so docs in more lists / higher up win. {@code k} (default 60) damps top ranks; smaller
 * {@code k} sharpens rank-1's influence.
 *
 * <p>Score policy: {@code Document.score} stays the original similarity; the fused score goes to
 * {@code metadata.rrf_score} on a fresh {@link Document}. Inputs are never mutated.
 */
@Component
public class RrfFuser {

    static final String RRF_SCORE_METADATA_KEY = "rrf_score";

    List<Document> fuse(List<List<Document>> rankedLists, int k, int cap) {
        return fuse(rankedLists, k, cap, 0);
    }

    /**
     * Fusion with a per-list fairness floor. When {@code minPerList > 0}, each non-empty list is
     * guaranteed at least {@code min(minPerList, its size)} of its documents, so a denser or longer
     * list can't dominate the capped output and starve another corpus. The floor is reserved
     * round-robin and degrades within {@code cap}; remaining slots fill by fused score, and the
     * final order is fused-score descending. {@code minPerList = 0} is plain top-{@code cap}
     * fusion.
     */
    List<Document> fuse(List<List<Document>> rankedLists, int k, int cap, int minPerList) {
        if (cap <= 0) {
            return List.of();
        }
        var ranked = rankByFusedScore(accumulateRrfScores(rankedLists, k));

        // Select up to `cap` ids: reserved floor first, then fill by fused score.
        var selected = new LinkedHashSet<String>();
        reserveFloor(rankedLists, minPerList, cap, selected);
        for (var acc : ranked) {
            if (selected.size() >= cap) {
                break;
            }
            selected.add(acc.doc.getId());
        }

        // Emit in fused-score order; a reserved low-score doc stays at its own rank.
        var fused = new ArrayList<Document>(selected.size());
        for (var acc : ranked) {
            if (selected.contains(acc.doc.getId())) {
                fused.add(withRrfScore(acc));
            }
        }
        return fused;
    }

    /**
     * Reserves each list's top documents into {@code selected}, round-robin for {@code minPerList}
     * rounds, stopping at {@code cap}: each round adds a list's highest-ranked not-yet-selected
     * doc.
     */
    private static void reserveFloor(
            List<List<Document>> rankedLists, int minPerList, int cap, Set<String> selected) {
        for (int round = 0; round < minPerList; round++) {
            for (var list : rankedLists) {
                if (selected.size() >= cap) {
                    return;
                }
                for (var doc : list) {
                    if (selected.add(doc.getId())) {
                        break; // reserved this list's next unseen doc for this round
                    }
                }
            }
        }
    }

    /** One accumulator per distinct doc id; each list adds {@code 1/(k + rank)} to its score. */
    private static Map<String, Accumulator> accumulateRrfScores(
            List<List<Document>> rankedLists, int k) {
        var byId = new LinkedHashMap<String, Accumulator>();
        for (var list : rankedLists) {
            int rank = 1;
            for (var doc : list) {
                double contribution = 1.0 / (k + rank);
                byId.computeIfAbsent(doc.getId(), id -> new Accumulator(doc)).score += contribution;
                rank++;
            }
        }
        return byId;
    }

    /**
     * Fused score descending; the map's insertion order breaks ties deterministically
     * (first-encountered document wins), which the stable sort preserves.
     */
    private static List<Accumulator> rankByFusedScore(Map<String, Accumulator> byId) {
        var ranked = new ArrayList<Accumulator>(byId.values());
        ranked.sort(Comparator.comparingDouble((Accumulator a) -> a.score).reversed());
        return ranked;
    }

    /** A fresh Document: original similarity kept as the score, fused score on the metadata. */
    private static Document withRrfScore(Accumulator acc) {
        var src = acc.doc;
        var metadata = new LinkedHashMap<String, Object>(src.getMetadata());
        metadata.put(RRF_SCORE_METADATA_KEY, acc.score);
        return Document.builder()
                .id(src.getId())
                .text(src.getText())
                .metadata(metadata)
                .score(src.getScore())
                .build();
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
