package com.devrag.agent.internal.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.core.io.ClassPathResource;

/**
 * Isolated unit tests — no Spring context. Mocks the {@link ChatClient} chain to drive the
 * classifier with canned LLM output. The real {@code prompts/router-classifier.md} is loaded as a
 * classpath resource because it's what {@link QueryClassifier} would see in production.
 */
@ExtendWith(MockitoExtension.class)
class QueryClassifierTest {

    @Mock ChatClient client;
    @Mock ChatClient.ChatClientRequestSpec requestSpec;
    @Mock ChatClient.CallResponseSpec callResponseSpec;

    QueryClassifier classifier;

    @BeforeEach
    void setUp() {
        classifier =
                new QueryClassifier(client, new ClassPathResource("prompts/router-classifier.md"));
    }

    @Test
    void classify_parsesBroadDecision() {
        stubChain(
                "{\"label\":\"BROAD\",\"confidence\":0.92,\"rationale\":\"high-level overview\"}");

        var decision = classifier.classify("What is Quarkus?");

        assertThat(decision.label()).isEqualTo(RoutingDecision.Label.BROAD);
        assertThat(decision.confidence()).isEqualTo(0.92);
        assertThat(decision.rationale()).isEqualTo("high-level overview");
    }

    @Test
    void classify_parsesSpecificDecision() {
        stubChain(
                "{\"label\":\"SPECIFIC\",\"confidence\":0.88,\"rationale\":\"names a config"
                        + " property\"}");

        var decision = classifier.classify("How do I set quarkus.http.port?");

        assertThat(decision.label()).isEqualTo(RoutingDecision.Label.SPECIFIC);
        assertThat(decision.confidence()).isEqualTo(0.88);
    }

    @Test
    void classify_invalidJson_failsSafeToSpecific() {
        stubChain("NOT_JSON_AT_ALL");

        var decision = classifier.classify("anything");

        assertThat(decision.label()).isEqualTo(RoutingDecision.Label.SPECIFIC);
        assertThat(decision.confidence()).isZero();
        assertThat(decision.rationale()).contains("parse-failed");
    }

    @Test
    void classify_confidenceClampedTo01() {
        // The record's compact constructor enforces clamping regardless of LLM output.
        stubChain("{\"label\":\"BROAD\",\"confidence\":2.5,\"rationale\":\"out-of-range\"}");

        var decision = classifier.classify("foo");

        assertThat(decision.confidence()).isEqualTo(1.0);
    }

    private void stubChain(String content) {
        when(client.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn(content);
    }
}
