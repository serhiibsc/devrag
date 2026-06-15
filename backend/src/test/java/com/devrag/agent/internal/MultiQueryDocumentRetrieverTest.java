package com.devrag.agent.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.devrag.agent.MultihopKeys;
import com.devrag.agent.RoutingKeys;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.retrieval.search.DocumentRetriever;

/**
 * Isolated tests for the multi-hop wrapper. The inner retriever is a Mockito mock; the executor is
 * a synchronous caller-thread executor so {@code supplyAsync} runs inline (deterministic, no real
 * concurrency). The real {@link RrfFuser} is used — its own algorithmic correctness is covered by
 * {@link RrfFuserTest}, here we only assert fan-out + fusion wiring.
 */
class MultiQueryDocumentRetrieverTest {

    private static final int RRF_K = 60;
    private static final int POST_FUSION_CAP = 10;
    private static final int PER_SUB_TOP_K = 5;

    private final DocumentRetriever inner = mock(DocumentRetriever.class);
    private final ExecutorService sameThread = new SameThreadExecutorService();
    private final RrfFuser fuser = new RrfFuser();

    private MultiQueryDocumentRetriever retriever() {
        return new MultiQueryDocumentRetriever(
                inner,
                sameThread,
                RRF_K,
                POST_FUSION_CAP,
                PER_SUB_TOP_K,
                fuser,
                new SimpleMeterRegistry());
    }

    private static Document doc(String id) {
        return Document.builder().id(id).text("t-" + id).score(0.5).build();
    }

    private static Query queryWith(String text, Map<String, Object> context) {
        return Query.builder().text(text).context(context).build();
    }

    @Test
    void bypass_whenSubQueriesAbsent() {
        Query q = queryWith("anything", new HashMap<>());
        when(inner.retrieve(q)).thenReturn(List.of(doc("a"), doc("b")));

        List<Document> out = retriever().retrieve(q);

        assertThat(out).extracting(Document::getId).containsExactly("a", "b");
        verify(inner).retrieve(q); // delegated to the single inner call
    }

    @Test
    void bypass_whenMultihopDisabled() {
        Map<String, Object> ctx = new HashMap<>();
        ctx.put(MultihopKeys.CTX_ENABLED, false);
        ctx.put(MultihopKeys.CTX_SUB_QUERIES, List.of("s1", "s2", "s3"));
        Query q = queryWith("anything", ctx);
        when(inner.retrieve(q)).thenReturn(List.of(doc("a")));

        List<Document> out = retriever().retrieve(q);

        assertThat(out).extracting(Document::getId).containsExactly("a");
        verify(inner).retrieve(q);
    }

    @Test
    void bypass_whenSingleSubQuery() {
        Map<String, Object> ctx = new HashMap<>();
        ctx.put(MultihopKeys.CTX_ENABLED, true);
        ctx.put(MultihopKeys.CTX_SUB_QUERIES, List.of("only one"));
        Query q = queryWith("anything", ctx);
        when(inner.retrieve(q)).thenReturn(List.of(doc("a")));

        List<Document> out = retriever().retrieve(q);

        assertThat(out).extracting(Document::getId).containsExactly("a");
        verify(inner).retrieve(q);
    }

    @Test
    void fanOut_threeSubQueries_threeInnerCallsAndFusedResult() {
        Map<String, Object> ctx = new HashMap<>();
        ctx.put(MultihopKeys.CTX_ENABLED, true);
        ctx.put(MultihopKeys.CTX_SUB_QUERIES, List.of("s1", "s2", "s3"));
        ctx.put(RoutingKeys.CTX_LABEL, "BROAD"); // routing.* must survive onto each sub-query
        Query q = queryWith("compositional", ctx);

        // Each sub-query returns a distinct ranked list; 'shared' appears in all three.
        when(inner.retrieve(any(Query.class)))
                .thenReturn(List.of(doc("a"), doc("shared")))
                .thenReturn(List.of(doc("b"), doc("shared")))
                .thenReturn(List.of(doc("c"), doc("shared")));

        List<Document> out = retriever().retrieve(q);

        // 3 fan-out calls.
        ArgumentCaptor<Query> captor = ArgumentCaptor.forClass(Query.class);
        verify(inner, org.mockito.Mockito.times(3)).retrieve(captor.capture());

        // 'shared' (in all 3 lists) fuses to the top.
        assertThat(out.get(0).getId()).isEqualTo("shared");
        // 6 docs retrieved pre-fusion, 4 unique post-fusion (a,b,c,shared).
        assertThat(out)
                .extracting(Document::getId)
                .containsExactlyInAnyOrder("shared", "a", "b", "c");

        // Each sub-query preserved routing.* and overrode topK to perSubTopK.
        assertThat(captor.getAllValues())
                .allSatisfy(
                        sub -> {
                            assertThat(sub.context()).containsEntry(RoutingKeys.CTX_LABEL, "BROAD");
                            assertThat(sub.context())
                                    .containsEntry(RoutingKeys.CTX_TOP_K, PER_SUB_TOP_K);
                            // routing.source must say multi-hop, not inherit the parent's verdict.
                            assertThat(sub.context())
                                    .containsEntry(
                                            RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_MULTIHOP_SUB);
                        });
        assertThat(captor.getAllValues()).extracting(Query::text).containsExactly("s1", "s2", "s3");

        // Observability counts written back into the original query context.
        assertThat(q.context()).containsEntry(MultihopKeys.CTX_PRE_FUSION_COUNT, 6);
        assertThat(q.context()).containsEntry(MultihopKeys.CTX_POST_FUSION_COUNT, 4);
    }

    @Test
    void fanOut_allSubQueriesEmpty_returnsEmptyFusedList() {
        Map<String, Object> ctx = new HashMap<>();
        ctx.put(MultihopKeys.CTX_ENABLED, true);
        ctx.put(MultihopKeys.CTX_SUB_QUERIES, List.of("s1", "s2"));
        Query q = queryWith("compositional", ctx);
        when(inner.retrieve(any(Query.class))).thenReturn(List.of());

        List<Document> out = retriever().retrieve(q);

        assertThat(out).isEmpty();
        verify(inner, org.mockito.Mockito.times(2)).retrieve(any(Query.class));
        assertThat(q.context()).containsEntry(MultihopKeys.CTX_PRE_FUSION_COUNT, 0);
        assertThat(q.context()).containsEntry(MultihopKeys.CTX_POST_FUSION_COUNT, 0);
    }

    @Test
    void fanOut_doesNotMutateOriginalQueryRoutingTopK() {
        Map<String, Object> ctx = new HashMap<>();
        ctx.put(MultihopKeys.CTX_ENABLED, true);
        ctx.put(MultihopKeys.CTX_SUB_QUERIES, List.of("s1", "s2"));
        ctx.put(RoutingKeys.CTX_TOP_K, 99); // original request topK
        Query q = queryWith("compositional", ctx);
        when(inner.retrieve(any(Query.class))).thenReturn(List.of(doc("a")));

        retriever().retrieve(q);

        // The original query's topK is untouched; only per-sub copies were overridden.
        assertThat(q.context()).containsEntry(RoutingKeys.CTX_TOP_K, 99);
    }

    /**
     * Minimal {@link ExecutorService} that runs every task synchronously on the caller's thread.
     */
    private static final class SameThreadExecutorService
            extends java.util.concurrent.AbstractExecutorService {
        @Override
        public void execute(Runnable command) {
            command.run();
        }

        @Override
        public void shutdown() {
            // No-op: nothing to release in a synchronous, caller-thread executor.
        }

        @Override
        public List<Runnable> shutdownNow() {
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return false;
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public boolean awaitTermination(long timeout, java.util.concurrent.TimeUnit unit) {
            return true;
        }
    }
}
