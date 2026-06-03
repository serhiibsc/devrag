package com.devrag.common;

import java.util.List;

/**
 * Per-response multi-hop summary. Null in {@link ResponseMetadata#multihop()} when fan-out did not
 * run, so atomic/bypass responses carry no empty block.
 */
public record MultihopMetadata(List<String> subQueries, int preFusionCount, int postFusionCount) {}
