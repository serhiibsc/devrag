package com.devrag.common.tei;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A parsed Folger play: {@code title} (first {@code <title>}, or null if none), the {@code cast}
 * map (person {@code xml:id} → display name), and the speeches + stage directions in document
 * order.
 */
public record TeiPlay(@Nullable String title, Map<String, String> cast, List<TeiNode> nodes) {}
