package com.devrag.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.devrag.agent.RagService;
import com.devrag.common.QueryRequest;
import com.devrag.common.QueryResponse;
import com.devrag.common.ResponseMetadata;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
        properties = {
            "spring.autoconfigure.exclude="
                    + "org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration,"
                    + "org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration,"
                    + "org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingAutoConfiguration,"
                    + "org.springframework.ai.model.ollama.autoconfigure.OllamaChatAutoConfiguration,"
                    + "org.springframework.ai.model.ollama.autoconfigure.OllamaEmbeddingAutoConfiguration,"
                    + "org.springframework.ai.model.ollama.autoconfigure.OllamaApiAutoConfiguration,"
                    + "org.springframework.ai.model.chat.memory.redis.autoconfigure.RedisChatMemoryAutoConfiguration",
            "spring.ai.anthropic.api-key=test-key",
        })
@AutoConfigureMockMvc
class CorrelationIdHttpPropagationTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean RagService ragService;

    @MockitoBean VectorStore vectorStore;

    @Test
    void echoesSuppliedCorrelationId() throws Exception {
        when(ragService.answer(any(QueryRequest.class), any(ChatClient.class)))
                .thenReturn(stubResponse("smoke-1"));

        mockMvc.perform(
                        post("/api/query")
                                .contentType(MediaType.APPLICATION_JSON)
                                .header("X-Correlation-Id", "smoke-1")
                                .content("{\"query\":\"test\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Correlation-Id", "smoke-1"));
    }

    @Test
    void generatesCorrelationId_whenHeaderAbsent() throws Exception {
        when(ragService.answer(any(QueryRequest.class), any(ChatClient.class)))
                .thenReturn(stubResponse(null));

        var result =
                mockMvc.perform(
                                post("/api/query")
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"query\":\"test\"}"))
                        .andExpect(status().isOk())
                        .andReturn();

        var id = result.getResponse().getHeader("X-Correlation-Id");
        assertThat(id)
                .isNotBlank()
                .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }

    @Test
    void returns400_onBlankQuery() throws Exception {
        mockMvc.perform(
                        post("/api/query")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"query\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    private QueryResponse stubResponse(String queryId) {
        return new QueryResponse(
                queryId,
                "answer",
                List.of(),
                new ResponseMetadata(
                        "claude-sonnet-4-6",
                        0,
                        10L,
                        200L,
                        0,
                        0,
                        "3.36.0",
                        List.of(),
                        null,
                        null,
                        null,
                        null));
    }
}
