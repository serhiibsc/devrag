package com.devrag.eval;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One cell of the ablation sweep (ADR-018). The embedding axis is a Spring profile ({@code local} →
 * Ollama / {@code devrag_bge_384}, {@code localai} → OpenAI / {@code devrag_oai_1536}), so it
 * varies by context boot, not per request. {@code routerEnabled} / {@code multihopEnabled} are
 * property overrides on that boot; {@code topK} varies per request.
 *
 * <p>{@code topK} is {@code null} where it is not the active lever and sweeping it would be
 * redundant: the router resolves topK per question when enabled, and multi-hop overrides each
 * sub-query with {@code per-sub-top-k} (ADR-014 D6.4), so a call-level topK is ignored in both.
 * That collapse is why {@link #matrix()} is 12 hand-built cells, not a 2×2×2×3 = 24 cross-product
 * (the dropped router-off × multihop-on × topK duplicates are covered by a single invariance
 * assertion in the harness instead).
 */
public record EvalVariant(
        String label,
        String embeddingProfile,
        boolean routerEnabled,
        boolean multihopEnabled,
        @Nullable Integer topK) {

    /** The 12 meaningful cells of the sweep. */
    public static List<EvalVariant> matrix() {
        List<EvalVariant> cells = new java.util.ArrayList<>();
        for (String profile : List.of("local", "localai")) {
            // router off, multi-hop off → topK is the active lever: sweep {3, 5, 10}.
            for (int topK : new int[] {3, 5, 10}) {
                cells.add(cell(profile, false, false, topK));
            }
            // router off, multi-hop on → per-sub override ignores call topK (n/a).
            cells.add(cell(profile, false, true, null));
            // router on, multi-hop off → router resolves topK per question (n/a).
            cells.add(cell(profile, true, false, null));
            // router on, multi-hop on → router + per-sub both apply (n/a).
            cells.add(cell(profile, true, true, null));
        }
        return List.copyOf(cells);
    }

    private static EvalVariant cell(
            String profile, boolean router, boolean multihop, @Nullable Integer topK) {
        String label =
                "%s|router=%s|multihop=%s|topK=%s"
                        .formatted(profile, router, multihop, topK == null ? "n/a" : topK);
        return new EvalVariant(label, profile, router, multihop, topK);
    }
}
