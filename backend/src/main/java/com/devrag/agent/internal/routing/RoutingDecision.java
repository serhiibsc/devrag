package com.devrag.agent.internal.routing;

/**
 * Structured output from {@link QueryClassifier} — the query router's verdict on a single query.
 *
 * <p>The {@link Label} drives downstream {@code topK} selection in {@code
 * PreRetrievalClassificationAdvisor}; the {@code rationale} is for log triage (lands in MDC
 * alongside the label and topK).
 *
 * <p>Fields are normalised: a null {@code label} defaults to {@link Label#SPECIFIC} (the
 * narrower/safer choice when the classifier fails), {@code confidence} is clamped to {@code [0.0,
 * 1.0]}, and {@code rationale} is never null. Callers therefore never null-check.
 */
public record RoutingDecision(Label label, double confidence, String rationale) {

    public RoutingDecision {
        if (label == null) {
            label = Label.SPECIFIC;
        }
        if (rationale == null) {
            rationale = "";
        }
        confidence = Math.max(0.0, Math.min(1.0, confidence));
    }

    /** Coarse routing label; maps 1:1 to a configured {@code topK} bucket. */
    public enum Label {
        BROAD,
        SPECIFIC
    }
}
