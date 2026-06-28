package com.devrag.agent.internal.answer;

/**
 * Strips the trailing {@code CITED: [..]} line out of a streamed answer so it never leaks to the UI
 * as prose, while the full text (including the citation line) is retained for server-side citation
 * hydration. Fed one streaming delta at a time; {@link #accept} returns the prose safe to emit now.
 *
 * <p>Robust to two things the LLM does unpredictably: (1) emitting {@code CITED:} with or without
 * the prompt-requested leading newline (the earlier {@code \nCITED:}-anchored check leaked the
 * whole line when the model dropped the newline), and (2) splitting the marker across deltas — a
 * short tail is held back so a half-arrived {@code CITED:} is never streamed as prose. Not
 * thread-safe by design: Reactor serialises {@code handle} per subscription, so one filter lives
 * per stream.
 */
final class CitedLineFilter {

    /** Marker the streaming prompt appends before the 1-based source indices. */
    static final String MARKER = "CITED:";

    /** Hold back the longest proper prefix of the marker so a split {@code CITED:} can't leak. */
    private static final int HOLDBACK = MARKER.length() - 1;

    private final StringBuilder buffer = new StringBuilder();
    private int emitted = 0;
    private boolean citedReached = false;

    /** Append a delta; return the prose to emit now (may be empty). */
    String accept(String delta) {
        buffer.append(delta);
        if (citedReached) {
            return "";
        }
        int marker = buffer.indexOf(MARKER);
        if (marker >= 0) {
            citedReached = true;
            String prose = buffer.substring(emitted, marker).stripTrailing();
            emitted = buffer.length();
            return prose;
        }
        int safeEnd = buffer.length() - HOLDBACK;
        if (safeEnd > emitted) {
            String prose = buffer.substring(emitted, safeEnd);
            emitted = safeEnd;
            return prose;
        }
        return "";
    }

    /**
     * Flush any held-back prose at stream end — non-empty only when no {@code CITED:} ever arrived.
     */
    String flush() {
        if (!citedReached && emitted < buffer.length()) {
            String prose = buffer.substring(emitted);
            emitted = buffer.length();
            return prose;
        }
        return "";
    }

    /** The full accumulated text, including the citation line (input to hydration). */
    String fullText() {
        return buffer.toString();
    }
}
