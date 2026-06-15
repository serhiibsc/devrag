package com.devrag.eval;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Offline retrieval metrics (ADR-018). Pure functions over a question's ranked retrieved-file list
 * and its golden set — no infra, so this is the one part of the eval covered by a CI unit test.
 */
public final class EvalMetrics {

    private EvalMetrics() {}

    /**
     * Recall@K at <em>file</em> granularity: golden files present among the first {@code k}
     * <em>distinct</em> retrieved files (keep-first dedupe), over {@code |golden|}. {@code
     * rankedFiles} is the chunk-ordered list (duplicate files allowed); dedupe happens here.
     */
    public static double recallAtK(List<String> rankedFiles, Set<String> golden, int k) {
        if (golden.isEmpty() || k <= 0) {
            return 0.0;
        }
        LinkedHashSet<String> topKDistinct = new LinkedHashSet<>();
        for (String file : rankedFiles) {
            topKDistinct.add(file);
            if (topKDistinct.size() >= k) {
                break;
            }
        }
        long hits = topKDistinct.stream().filter(golden::contains).count();
        return (double) hits / golden.size();
    }

    /**
     * Reciprocal rank over the raw <em>chunk</em> order (NOT file-deduped): {@code 1 / (1-based
     * position of the first chunk whose file is golden)}, or {@code 0} when no chunk hits. K-free,
     * so it is the directly comparable cross-cell number.
     */
    public static double reciprocalRank(List<String> rankedChunkFiles, Set<String> golden) {
        for (int i = 0; i < rankedChunkFiles.size(); i++) {
            if (golden.contains(rankedChunkFiles.get(i))) {
                return 1.0 / (i + 1);
            }
        }
        return 0.0;
    }
}
