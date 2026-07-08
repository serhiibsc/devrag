/**
 * Hybrid-retrieval (dense + BM25-style sparse) primitives shared by ingestion and retrieval: the
 * stateless sparse encoder, the named-vector collection schema, and the raw-client payload codec.
 * Exposed as the {@code common :: sparse} named interface so both modules bind the exact same
 * encoder and schema constants — ingest-side and query-side tokenization MUST be byte-identical or
 * the sparse arm silently contributes nothing (ADR-017 D3).
 */
@org.springframework.modulith.NamedInterface("sparse")
@NullMarked
package com.devrag.common.sparse;

import org.jspecify.annotations.NullMarked;
