package com.devrag.common.sparse;

import java.util.List;

/**
 * A Qdrant-shaped sparse vector: parallel {@code indices[i] → values[i]} pairs, indices sorted by
 * unsigned value and unique. Plain lists (no {@code io.qdrant} types) so {@code common} stays
 * client-agnostic; the lists feed {@code VectorFactory.vector(values, indices)} / {@code
 * QueryFactory.nearest(values, indices)} directly. Indices are u32 token hashes carried in Java
 * ints (the sign bit is just the high bit of the unsigned index — Qdrant treats them as u32).
 */
public record SparseVector(List<Integer> indices, List<Float> values) {

    public SparseVector {
        indices = List.copyOf(indices);
        values = List.copyOf(values);
        if (indices.size() != values.size()) {
            throw new IllegalArgumentException(
                    "indices/values length mismatch: " + indices.size() + " vs " + values.size());
        }
    }

    public boolean isEmpty() {
        return indices.isEmpty();
    }
}
