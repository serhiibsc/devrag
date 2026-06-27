package com.devrag.agent.internal;

/**
 * Central registry of Spring AI advisor {@code getOrder()} values, so the relative ordering of the
 * per-request advisor chain is visible in one place rather than spread across the advisor classes
 * (ADR-013/015). Lower order runs first in {@code before()} and last in {@code after()}:
 *
 * <pre>
 *   CLASSIFICATION (-100) → MEMORY (-50) → RETRIEVAL_AUGMENTATION (0)
 * </pre>
 *
 * <p>Memory must run after classification (which resolves {@code topK}) and before RAA (which
 * retrieves): the conversation history should expand the query before retrieval, but the routing
 * decision does not depend on memory.
 */
public final class AdvisorOrders {

    private AdvisorOrders() {}

    /** Pre-retrieval router + decomposer; must precede everything that reads routing/multihop. */
    public static final int CLASSIFICATION = -100;

    /** Conversation memory; after classification, before retrieval augmentation. */
    public static final int MEMORY = -50;

    /**
     * Spring AI's {@code RetrievalAugmentationAdvisor} default order. Declared here for visibility;
     * RAA sets this itself — we do not override it.
     */
    public static final int RETRIEVAL_AUGMENTATION = 0;
}
