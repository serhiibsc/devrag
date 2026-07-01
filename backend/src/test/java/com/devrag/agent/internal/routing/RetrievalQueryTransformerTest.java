package com.devrag.agent.internal.routing;

import static org.assertj.core.api.Assertions.assertThat;

import com.devrag.agent.RoutingKeys;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.rag.Query;

class RetrievalQueryTransformerTest {

    private final RetrievalQueryTransformer transformer = new RetrievalQueryTransformer();

    @Test
    void swapsTextToRewrite_whenPresent_preservingHistoryAndContext() {
        List<Message> history = List.of(new UserMessage("what are dev services?"));
        Query query =
                Query.builder()
                        .text("how do I disable them?")
                        .history(history)
                        .context(
                                Map.of(
                                        RoutingKeys.CTX_RETRIEVAL_QUERY,
                                        "how to disable Quarkus dev services",
                                        "other",
                                        "kept"))
                        .build();

        Query out = transformer.transform(query);

        assertThat(out.text()).isEqualTo("how to disable Quarkus dev services");
        assertThat(out.history()).isEqualTo(history);
        assertThat(out.context()).containsEntry("other", "kept");
    }

    @Test
    void noOp_whenKeyAbsent() {
        Query query = Query.builder().text("standalone question").context(Map.of()).build();

        assertThat(transformer.transform(query).text()).isEqualTo("standalone question");
    }

    @Test
    void noOp_whenRewriteBlankOrEqualsText() {
        Query equalsText =
                Query.builder()
                        .text("standalone")
                        .context(Map.of(RoutingKeys.CTX_RETRIEVAL_QUERY, "standalone"))
                        .build();
        Query blank =
                Query.builder()
                        .text("standalone")
                        .context(Map.of(RoutingKeys.CTX_RETRIEVAL_QUERY, "   "))
                        .build();

        assertThat(transformer.transform(equalsText).text()).isEqualTo("standalone");
        assertThat(transformer.transform(blank).text()).isEqualTo("standalone");
    }
}
