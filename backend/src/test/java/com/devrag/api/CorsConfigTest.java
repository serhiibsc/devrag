package com.devrag.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.devrag.agent.ConversationService;
import com.devrag.agent.RagService;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Verifies the {@code /api/**} CORS contract (ADR-015 D7.8): preflight from the configured origin
 * is allowed with the expected headers; an unconfigured origin is rejected.
 */
@WebMvcTest(QueryController.class)
@Import(CorsConfig.class)
@TestPropertySource(properties = "app.cors.allowed-origin=http://localhost:5173")
class CorsConfigTest {

    private static final String ALLOWED_ORIGIN = "http://localhost:5173";

    @Autowired MockMvc mockMvc;

    @MockitoBean RagService ragService;
    @MockitoBean ChatClient chatClient;
    @MockitoBean ConversationService conversationService;

    @Test
    void preflight_fromAllowedOrigin_succeeds() throws Exception {
        mockMvc.perform(
                        options("/api/query/stream")
                                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                                .header(
                                        HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS,
                                        "Content-Type,X-Session-Id"))
                .andExpect(status().isOk())
                .andExpect(
                        header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ALLOWED_ORIGIN));
    }

    @Test
    void preflight_forDelete_isAllowed() throws Exception {
        // Admin conversation panel issues DELETE (ADR-016 D8.4); preflight must permit it.
        mockMvc.perform(
                        options("/api/admin/conversations/sess-1")
                                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "DELETE"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ALLOWED_ORIGIN))
                .andExpect(
                        header().string(
                                        HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS,
                                        org.hamcrest.Matchers.containsString("DELETE")));
    }

    @Test
    void preflight_fromDisallowedOrigin_isRejected() throws Exception {
        mockMvc.perform(
                        options("/api/query/stream")
                                .header(HttpHeaders.ORIGIN, "https://evil.example.com")
                                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isForbidden());
    }
}
