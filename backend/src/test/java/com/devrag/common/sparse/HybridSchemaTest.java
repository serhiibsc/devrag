package com.devrag.common.sparse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.common.util.concurrent.Futures;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.grpc.Collections.PayloadSchemaType;
import io.qdrant.client.grpc.Points.UpdateResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class HybridSchemaTest {

    /**
     * The strict-mode contract: a keyword payload index for EVERY {@code FilterSpec} axis (incl.
     * the added {@code play}). The serve paths call this to self-heal an index a post-ingest field
     * addition left missing — a gap that 500s a filtered query on managed Qdrant.
     */
    @Test
    void ensureFilterIndexes_buildsAKeywordIndexForEveryFilterField() {
        var client = mock(QdrantClient.class);
        when(client.createPayloadIndexAsync(
                        anyString(),
                        anyString(),
                        any(PayloadSchemaType.class),
                        any(),
                        any(),
                        any(),
                        any()))
                .thenReturn(Futures.immediateFuture(UpdateResult.getDefaultInstance()));

        HybridSchema.ensureFilterIndexes(client, "devrag_drama_1536_h");

        var field = ArgumentCaptor.forClass(String.class);
        verify(client, times(HybridSchema.FILTER_FIELDS.size()))
                .createPayloadIndexAsync(
                        eq("devrag_drama_1536_h"),
                        field.capture(),
                        eq(PayloadSchemaType.Keyword),
                        any(),
                        any(),
                        any(),
                        any());
        assertThat(field.getAllValues()).isEqualTo(HybridSchema.FILTER_FIELDS);
    }
}
