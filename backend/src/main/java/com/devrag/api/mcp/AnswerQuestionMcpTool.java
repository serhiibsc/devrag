package com.devrag.api.mcp;

import com.devrag.agent.RagService;
import com.devrag.common.Citation;
import com.devrag.common.QueryResponse;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.mcp.annotation.McpMeta;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * {@code answer_question} MCP tool: answers a Quarkus question via the Day-3 RAG pipeline and
 * returns Markdown for a human/Claude-Desktop consumer (ADR-012 D12.4 — asymmetric return shapes).
 *
 * <p><b>Statelessness (invariant #1, ADR-012 D12.2):</b> this tool delegates to {@link RagService},
 * which builds its ChatClient without a {@code MessageChatMemoryAdvisor}; the MCP host owns the
 * conversation. The {@code mcpStateless} ChatClient bean remains the forward contract enforced by
 * Step-7's ArchUnit rule (no default ChatClient injection in {@code com.devrag.api.mcp}).
 *
 * <p><b>_meta surfacing — verification result:</b> Spring AI MCP M7 <em>does</em> surface request
 * {@code _meta} to {@code @McpTool} methods. Declaring an {@link McpMeta} parameter causes {@code
 * AbstractMcpToolMethodCallback} to inject {@code new McpMeta(callToolRequest.meta())}. So the
 * correlation ID is read from {@code _meta.correlationId} directly, with {@link UUID} only as a
 * fallback when the client omits it. (Contrast the ADR-012 D12.5 caveat, which anticipated a
 * UUID-only fallback if M7 did not expose {@code _meta}; it does.)
 */
@Slf4j
@Component
public class AnswerQuestionMcpTool {

    private static final String TOOL_NAME = "answer_question";
    private static final String TOOL_DESCRIPTION =
            "Answer a Quarkus question using documentation retrieval. Returns Markdown with"
                    + " inline citations.";

    private static final String PARAM_QUERY_DESCRIPTION = "The Quarkus question to answer.";
    private static final String PARAM_TOP_K_DESCRIPTION =
            "Optional. Number of documentation chunks to retrieve (1-50). If omitted, the query"
                    + " router auto-selects (broad → 10, specific → 3).";

    // Markdown rendering
    private static final String MD_SOURCES_HEADER = "\n\n**Sources:**\n";
    private static final String MD_CITATION_DOT = ". ";
    private static final String MD_URL_SEPARATOR = " — ";

    /** Matches {@code @Max} on {@link com.devrag.common.QueryRequest#topK()}. */
    private static final int MAX_TOP_K = 50;

    private final RagService ragService;
    private final ChatClient chatClient;

    /**
     * Injects the stateless ChatClient (invariant #16): MCP tools are pure functions of their
     * arguments, so no {@code MessageChatMemoryAdvisor} may be in play. The qualifier is enforced
     * by {@code McpToolArchitectureTest}.
     */
    public AnswerQuestionMcpTool(
            RagService ragService, @Qualifier("mcpStateless") ChatClient chatClient) {
        this.ragService = ragService;
        this.chatClient = chatClient;
    }

    @McpTool(name = TOOL_NAME, description = TOOL_DESCRIPTION)
    public String answer(
            @McpToolParam(description = PARAM_QUERY_DESCRIPTION, required = true) String query,
            @McpToolParam(description = PARAM_TOP_K_DESCRIPTION, required = false)
                    @Nullable Integer topK,
            McpMeta meta) {

        return McpCorrelation.withCorrelationId(
                meta.meta(),
                correlationId -> {
                    var response = ragService.answer(query, normalizeTopK(topK), chatClient);
                    log.debug(
                            "answer_question correlationId={} chunks={} citations={}",
                            correlationId,
                            response.metadata().chunksRetrieved(),
                            response.citations().size());
                    return toMarkdown(response);
                });
    }

    /**
     * Clamps an explicit {@code topK} to {@code [1, MAX_TOP_K]}; passes {@code null} through so the
     * Day-5 router classifies the query and picks {@code topK} (see {@code RagService.callLlm}).
     */
    private static @Nullable Integer normalizeTopK(@Nullable Integer topK) {
        if (topK == null) {
            return null;
        }
        return Math.clamp(topK, 1, MAX_TOP_K);
    }

    /**
     * Renders {@link QueryResponse} as Markdown: the answer body followed by a numbered Sources
     * footer. Citation ids are 1-based ({@code CitationHydrator}) and match any inline {@code [n]}
     * refs in the answer body. The footer is omitted when there are no citations (e.g. a "not
     * covered" answer).
     */
    private static String toMarkdown(QueryResponse response) {
        StringBuilder sb = new StringBuilder(response.answer());
        List<Citation> citations = response.citations();
        if (!citations.isEmpty()) {
            sb.append(MD_SOURCES_HEADER);
            for (Citation c : citations) {
                sb.append(c.id()).append(MD_CITATION_DOT).append(c.title());
                if (c.url() != null && !c.url().isBlank()) {
                    sb.append(MD_URL_SEPARATOR).append(c.url());
                }
                sb.append('\n');
            }
        }
        return sb.toString().stripTrailing();
    }
}
