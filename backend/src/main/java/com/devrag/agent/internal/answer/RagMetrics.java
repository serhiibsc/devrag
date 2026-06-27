package com.devrag.agent.internal.answer;

import com.devrag.agent.MetricNames;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Component;

/**
 * Query-path metrics (ADR-018): the {@code total}/{@code llm} timers (tagged by routing label only
 * — low cardinality) and the prompt/completion token-count summaries. Extracted out of {@code
 * RagService} so the orchestrator stays free of metric plumbing.
 */
@Component
public class RagMetrics {

    private final MeterRegistry meterRegistry;

    public RagMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void recordTotal(long millis, String routing) {
        recordTimer(MetricNames.TOTAL, millis, routing);
    }

    public void recordLlm(long millis, String routing) {
        recordTimer(MetricNames.LLM, millis, routing);
    }

    private void recordTimer(String name, long millis, String routing) {
        Timer.builder(name)
                .tag("routing", routing)
                .register(meterRegistry)
                .record(Duration.ofMillis(millis));
    }

    /**
     * Records token usage to the {@code devrag.rag.tokens} summary (tagged {@code
     * type=input|output}) and returns the counts for the response metadata — extracted once, used
     * for both.
     */
    public TokenCounts recordTokens(@Nullable ChatResponse response) {
        var usage = response == null ? null : response.getMetadata().getUsage();
        if (usage == null) {
            return TokenCounts.ZERO;
        }
        int in = orZero(usage.getPromptTokens());
        int out = orZero(usage.getCompletionTokens());
        tokenSummary("input").record(in);
        tokenSummary("output").record(out);
        return new TokenCounts(in, out);
    }

    private static int orZero(@Nullable Integer value) {
        return value == null ? 0 : value;
    }

    private DistributionSummary tokenSummary(String type) {
        return DistributionSummary.builder(MetricNames.TOKENS)
                .tag("type", type)
                .register(meterRegistry);
    }

    /** Prompt + completion token counts for one request. */
    public record TokenCounts(int input, int output) {
        public static final TokenCounts ZERO = new TokenCounts(0, 0);
    }
}
