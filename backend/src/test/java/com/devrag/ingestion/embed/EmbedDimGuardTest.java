package com.devrag.ingestion.embed;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;

class EmbedDimGuardTest {

    @Test
    void throwsWhenCollectionSuffixDoesNotMatchModelDimension() {
        var model = mock(EmbeddingModel.class);
        when(model.dimensions()).thenReturn(1536);
        var guard = new EmbedDimGuard(model, "devrag_wrong_999");

        assertThatThrownBy(guard::guard)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("EmbedDimGuard FAILED");
    }

    @Test
    void passesWhenCollectionSuffixMatchesModelDimension() {
        var model = mock(EmbeddingModel.class);
        when(model.dimensions()).thenReturn(1536);
        var guard = new EmbedDimGuard(model, "devrag_oai_1536");

        assertThatCode(guard::guard).doesNotThrowAnyException();
    }

    @Test
    void passesOnHybridCollectionWithMatchingDimBeforeSuffix() {
        var model = mock(EmbeddingModel.class);
        when(model.dimensions()).thenReturn(1024);
        var guard = new EmbedDimGuard(model, "devrag_drama_1024_h");

        assertThatCode(guard::guard).doesNotThrowAnyException();
    }

    @Test
    void throwsOnHybridCollectionWithWrongDim() {
        var model = mock(EmbeddingModel.class);
        when(model.dimensions()).thenReturn(1536);
        var guard = new EmbedDimGuard(model, "devrag_drama_1024_h");

        assertThatThrownBy(guard::guard)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("EmbedDimGuard FAILED");
    }
}
