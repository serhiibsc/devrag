package com.devrag.agent.internal;

import com.devrag.retrieval.FilterSpec;

/**
 * One federated sub-query: its text, the corpus the router chose for it, and the drama filter
 * inferred for it ({@link FilterSpec#none()} for non-drama sub-queries). Produced by {@code
 * PreRetrievalPlanner} in "auto" mode and consumed by {@code MultiHopRetriever}, which routes each
 * sub-query to its own corpus instead of inheriting the parent's single corpus (ROADMAP → federated
 * per-sub-query retrieval). A module-internal wire object: it rides {@code Query.context()} under
 * {@code CorpusKeys.CTX_SUB_PLANS} and never crosses the {@code agent} module boundary.
 */
public record SubQueryPlan(String text, String corpusId, FilterSpec filter) {}
