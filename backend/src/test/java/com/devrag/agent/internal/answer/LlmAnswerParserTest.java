package com.devrag.agent.internal.answer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

class LlmAnswerParserTest {

    private final LlmAnswerParser parser = new LlmAnswerParser();

    private static ChatResponse response(String content) {
        return ChatResponse.builder()
                .generations(List.of(new Generation(new AssistantMessage(content))))
                .build();
    }

    @Test
    void cleanJson_parsesAnswerAndIndices() {
        var parsed =
                parser.parse(
                        response(
                                "{\"answer\":\"Use quarkus.http.ssl-* properties.\",\"citedSourceIndices\":[1,3]}"));

        assertThat(parsed.answer()).isEqualTo("Use quarkus.http.ssl-* properties.");
        assertThat(parsed.citedSourceIndices()).containsExactly(1, 3);
        assertThat(parsed.warnings()).isEmpty();
    }

    @Test
    void proseBeforeJsonEnvelope_recoversTheEmbeddedObject_noLeak_noWarning() {
        // Observed on refusals (live Q9): the model prepends the sentence, then emits the envelope.
        // The plain convert fails; we recover the embedded {...} instead of leaking the raw text.
        var parsed =
                parser.parse(
                        response(
                                "The provided sources do not cover this topic.  "
                                        + "{\"answer\":\"The provided sources do not cover this"
                                        + " topic.\",\"citedSourceIndices\":[]}"));

        assertThat(parsed.answer()).isEqualTo("The provided sources do not cover this topic.");
        assertThat(parsed.answer()).doesNotContain("{").doesNotContain("citedSourceIndices");
        assertThat(parsed.citedSourceIndices()).isEmpty();
        assertThat(parsed.warnings()).isEmpty();
    }

    @Test
    void unparseableWithNoJsonObject_degradesToRawPlusWarning() {
        var parsed = parser.parse(response("NOT_JSON_AT_ALL"));

        assertThat(parsed.answer()).isEqualTo("NOT_JSON_AT_ALL");
        assertThat(parsed.citedSourceIndices()).isEmpty();
        assertThat(parsed.warnings()).containsExactly(LlmAnswerParser.PARSE_FAILED_WARNING);
    }
}
