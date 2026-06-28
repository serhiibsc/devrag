package com.devrag.agent.internal.answer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Locks the streaming citation-line suppression — the regression where {@code CITED: [1, 2]} leaked
 * into the visible answer (and citations vanished) when Sonnet emitted the marker without the
 * prompt-requested leading newline. Drives the filter exactly as the SSE handler does: feed deltas,
 * concatenate the emitted prose, then flush.
 */
class CitedLineFilterTest {

    private static String run(List<String> deltas) {
        CitedLineFilter filter = new CitedLineFilter();
        StringBuilder emitted = new StringBuilder();
        for (String d : deltas) {
            emitted.append(filter.accept(d));
        }
        emitted.append(filter.flush());
        return emitted.toString();
    }

    @Test
    void suppressesCitedLineWithLeadingNewline() {
        String prose = run(List.of("Quarkus is fast.[1]", "\nCITED: [1]"));
        assertThat(prose).isEqualTo("Quarkus is fast.[1]");
        assertThat(prose).doesNotContain("CITED");
    }

    @Test
    void suppressesCitedLineWithoutLeadingNewline() {
        // The reported regression: no newline before CITED, all in one delta.
        String prose = run(List.of("Quarkus is fast.[1] CITED: [1, 2]"));
        assertThat(prose).isEqualTo("Quarkus is fast.[1]");
        assertThat(prose).doesNotContain("CITED");
    }

    @Test
    void suppressesCitedLineWhenMarkerSplitsAcrossDeltas() {
        String prose = run(List.of("Answer text.", "\nCI", "TED:", " [1, 2]"));
        assertThat(prose).isEqualTo("Answer text.");
        assertThat(prose).doesNotContain("CI");
    }

    @Test
    void emitsAllProseWhenNoCitedLinePresent() {
        // Held-back tail must be flushed at stream end, not dropped.
        String prose = run(List.of("Just ", "some prose ", "no marker"));
        assertThat(prose).isEqualTo("Just some prose no marker");
    }

    @Test
    void fullTextRetainsCitedLineForHydration() {
        CitedLineFilter filter = new CitedLineFilter();
        filter.accept("Answer.");
        filter.accept(" CITED: [3]");
        assertThat(filter.fullText()).isEqualTo("Answer. CITED: [3]");
    }
}
