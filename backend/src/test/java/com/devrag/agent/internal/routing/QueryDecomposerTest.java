package com.devrag.agent.internal.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.devrag.agent.internal.MultihopProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.core.io.ClassPathResource;

/**
 * Isolated unit tests — no Spring context. Mocks the {@link ChatClient} chain to drive the
 * decomposer with canned LLM output. The real {@code prompts/decompose.md} is loaded as a classpath
 * resource because it's what {@link QueryDecomposer} would see in production.
 */
@ExtendWith(MockitoExtension.class)
class QueryDecomposerTest {

    private static final int MAX_SUB_QUERIES = 4;

    @Mock ChatClient client;
    @Mock ChatClient.ChatClientRequestSpec requestSpec;
    @Mock ChatClient.CallResponseSpec callResponseSpec;

    private QueryDecomposer decomposer() {
        return new QueryDecomposer(
                client,
                new ClassPathResource("prompts/decompose.md"),
                new MultihopProperties(true, 5, 10, 60, MAX_SUB_QUERIES, 2));
    }

    @Test
    void decompose_parsesMultiSubQueryResult() {
        stubChain(
                "{\"subQueries\":[\"configure a datasource in Quarkus\",\"use Hibernate ORM with"
                        + " Panache\"],\"rationale\":\"compositional split\"}");

        var decomposition =
                decomposer()
                        .decompose(
                                "How do I configure a datasource and use it with Hibernate"
                                        + " Panache?");

        assertThat(decomposition.subQueries())
                .containsExactly(
                        "configure a datasource in Quarkus", "use Hibernate ORM with Panache");
        assertThat(decomposition.rationale()).isEqualTo("compositional split");
    }

    @Test
    void decompose_atomicQuery_returnsSingleElementList() {
        stubChain(
                "{\"subQueries\":[\"What is the default value of quarkus.http.port?\"],"
                        + "\"rationale\":\"atomic\"}");

        var decomposition =
                decomposer().decompose("What is the default value of quarkus.http.port?");

        assertThat(decomposition.subQueries()).hasSize(1);
        assertThat(decomposition.rationale()).isEqualTo("atomic");
    }

    @Test
    void decompose_overCap_truncatesAndKeepsRationale() {
        stubChain(
                "{\"subQueries\":[\"q1\",\"q2\",\"q3\",\"q4\",\"q5\",\"q6\"],"
                        + "\"rationale\":\"too many\"}");

        var decomposition = decomposer().decompose("a sprawling query");

        assertThat(decomposition.subQueries())
                .hasSize(MAX_SUB_QUERIES)
                .containsExactly("q1", "q2", "q3", "q4");
        assertThat(decomposition.rationale()).isEqualTo("too many");
    }

    @Test
    void decompose_invalidJson_failsSafeToSingleQuery() {
        stubChain("NOT_JSON_AT_ALL");

        var decomposition = decomposer().decompose("anything");

        assertThat(decomposition.subQueries()).containsExactly("anything");
        assertThat(decomposition.rationale()).isEqualTo("fail-safe-decomposer-error");
    }

    @Test
    void decompose_emptyList_failsSafeToSingleQuery() {
        stubChain("{\"subQueries\":[],\"rationale\":\"model returned nothing useful\"}");

        var decomposition = decomposer().decompose("some query");

        assertThat(decomposition.subQueries()).containsExactly("some query");
        assertThat(decomposition.rationale()).isEqualTo("fail-safe-decomposer-error");
    }

    private void stubChain(String content) {
        when(client.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn(content);
    }
}
