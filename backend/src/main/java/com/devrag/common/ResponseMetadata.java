package com.devrag.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import org.jspecify.annotations.Nullable;

public record ResponseMetadata(
        String model,
        int chunksRetrieved,
        long retrievalMs,
        long llmMs,
        String quarkusRef,
        List<String> warnings,
        // Day-6: present only when multi-hop fan-out ran for this request; omitted from JSON
        // otherwise so atomic/bypass responses don't carry an empty block.
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable MultihopMetadata multihop) {}
