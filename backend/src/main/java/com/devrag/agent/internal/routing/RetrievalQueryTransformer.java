package com.devrag.agent.internal.routing;

import com.devrag.agent.RoutingKeys;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.preretrieval.query.transformation.QueryTransformer;
import org.springframework.stereotype.Component;

/**
 * RAA pre-retrieval transformer: swaps the retrieval query to the contextualizer's standalone
 * rewrite when one is present ({@link RoutingKeys#CTX_RETRIEVAL_QUERY} on the query context), so
 * RAA retrieves on the history-resolved question while the prompt's user message stays the verbatim
 * follow-up (chat memory then stores what the user actually typed). A no-op when
 * the key is absent (first turn / session-less / nothing rewritten), preserving the query text,
 * history, and context unchanged.
 */
@Component
public class RetrievalQueryTransformer implements QueryTransformer {

    @Override
    public Query transform(Query query) {
        Object rewritten = query.context().get(RoutingKeys.CTX_RETRIEVAL_QUERY);
        if (rewritten instanceof String standalone
                && !standalone.isBlank()
                && !standalone.equals(query.text())) {
            return query.mutate().text(standalone).build();
        }
        return query;
    }
}
