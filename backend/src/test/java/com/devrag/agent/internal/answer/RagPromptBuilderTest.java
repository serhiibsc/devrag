package com.devrag.agent.internal.answer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.devrag.agent.CorpusKeys;
import com.devrag.agent.RoutingKeys;
import com.devrag.agent.internal.routing.FilterExtractor;
import com.devrag.agent.internal.routing.PreRetrievalClassificationAdvisor;
import com.devrag.agent.internal.routing.QueryContextualizer;
import com.devrag.common.QueryRequest;
import com.devrag.retrieval.FilterSpec;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;

@ExtendWith(MockitoExtension.class)
class RagPromptBuilderTest {

    @Mock ChatClient client;
    @Mock ChatClient.ChatClientRequestSpec spec;
    @Mock ChatClient.AdvisorSpec advisorSpec;
    @Mock RetrievalAugmentationAdvisor ragAdvisor;
    @Mock PreRetrievalClassificationAdvisor classificationAdvisor;
    @Mock MessageChatMemoryAdvisor memoryAdvisor;
    @Mock QueryContextualizer contextualizer;
    @Mock FilterExtractor filterExtractor;

    @SuppressWarnings("unchecked")
    private void stubPromptChain() {
        when(client.prompt()).thenReturn(spec);
        var consumerClass = (Class<Consumer<ChatClient.AdvisorSpec>>) (Class<?>) Consumer.class;
        // Invoke the advisors consumer against a mock AdvisorSpec so we can assert its params.
        when(spec.advisors(any(consumerClass)))
                .thenAnswer(
                        inv -> {
                            inv.<Consumer<ChatClient.AdvisorSpec>>getArgument(0)
                                    .accept(advisorSpec);
                            return spec;
                        });
        when(spec.system(anyString())).thenReturn(spec);
        when(spec.user(anyString())).thenReturn(spec);
    }

    private RagPromptBuilder builder() {
        return new RagPromptBuilder(
                ragAdvisor, classificationAdvisor, memoryAdvisor, contextualizer, filterExtractor);
    }

    @Test
    void rewrittenFollowUp_keepsVerbatimUserMessage_andSetsRetrievalQueryParam() {
        when(contextualizer.contextualize(anyString(), any()))
                .thenReturn("how to disable Quarkus dev services");
        stubPromptChain();

        var built =
                builder()
                        .build(
                                new QueryRequest("how do I disable them?", null)
                                        .withSessionId("s1"),
                                client,
                                "sys");

        assertThat(built.interpretedQuery()).isEqualTo("how to disable Quarkus dev services");
        // Memory + the replayed transcript get the verbatim follow-up…
        verify(spec).user("how do I disable them?");
        // …while retrieval/classification get the rewrite via the advisor context.
        verify(advisorSpec)
                .param(RoutingKeys.CTX_RETRIEVAL_QUERY, "how to disable Quarkus dev services");
    }

    @Test
    void noRewrite_setsNoRetrievalQueryParam_andVerbatimUser() {
        when(contextualizer.contextualize(anyString(), any()))
                .thenAnswer(
                        inv ->
                                inv.getArgument(
                                        0)); // pass-through (first turn / already standalone)
        stubPromptChain();

        var built =
                builder()
                        .build(
                                new QueryRequest("a standalone question", null).withSessionId("s1"),
                                client,
                                "sys");

        assertThat(built.interpretedQuery()).isNull();
        verify(spec).user("a standalone question");
        verify(advisorSpec, never()).param(eq(RoutingKeys.CTX_RETRIEVAL_QUERY), any());
    }

    @Test
    void pinnedDrama_infersSpeakerFilter_setsCtxFilter_andSurfacesLabel() {
        when(contextualizer.contextualize(anyString(), any()))
                .thenAnswer(inv -> inv.getArgument(0));
        when(filterExtractor.extract("What does Hamlet say about death?"))
                .thenReturn(new FilterSpec(List.of("HAMLET"), null, null, null));
        stubPromptChain();

        var built =
                builder()
                        .build(
                                new QueryRequest("What does Hamlet say about death?", null)
                                        .withCorpus("drama"),
                                client,
                                "sys");

        // Inferred filter is applied to retrieval AND surfaced as a chip label.
        assertThat(built.inferredFilter()).isEqualTo("HAMLET");
        verify(advisorSpec)
                .param(CorpusKeys.CTX_FILTER, new FilterSpec(List.of("HAMLET"), null, null, null));
    }

    @Test
    void nonDramaCorpus_neverCallsExtractor_noInferredFilter() {
        when(contextualizer.contextualize(anyString(), any()))
                .thenAnswer(inv -> inv.getArgument(0));
        stubPromptChain();

        var built = builder().build(new QueryRequest("How do I enable CORS?", null), client, "sys");

        assertThat(built.inferredFilter()).isNull();
        verify(filterExtractor, never()).extract(anyString());
    }
}
