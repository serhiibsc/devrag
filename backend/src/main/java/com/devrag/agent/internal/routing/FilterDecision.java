package com.devrag.agent.internal.routing;

import java.util.List;
import org.jspecify.annotations.Nullable;

record FilterDecision(
        @Nullable List<String> characters,
        @Nullable String act,
        @Nullable String scene,
        @Nullable String play,
        double confidence,
        String rationale) {}
