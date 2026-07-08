package com.devrag.api.mcp;

import com.devrag.agent.RagService;
import com.devrag.common.QueryResponse;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.mcp.annotation.McpMeta;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * {@code answer_question} MCP tool: answers a Quarkus question via the RAG pipeline and returns
 * Markdown for a human/Claude-Desktop consumer (asymmetric return shapes).
 *
 * <p><b>Statelessness:</b> this tool delegates to {@link RagService}, which builds its ChatClient
 * without a {@code MessageChatMemoryAdvisor}; the MCP host owns the conversation. The {@code
 * mcpStateless} ChatClient bean remains the forward contract.
 */
@Slf4j
@Component
public class AnswerQuestionMcpTool {

    private static final String TOOL_NAME = "answer_question";
    private static final String TOOL_DESCRIPTION =
            "Answer a question from a DevRAG corpus (Quarkus docs or Shakespeare drama) using"
                    + " retrieval. Returns Markdown with inline citations.";

    private static final String PARAM_QUERY_DESCRIPTION = "The question to answer.";
    private static final String PARAM_TOP_K_DESCRIPTION =
            "Optional. Number of documentation chunks to retrieve (1-50). If omitted, the query"
                    + " router auto-selects (broad → 10, specific → 3).";
    private static final String PARAM_CORPUS_DESCRIPTION =
            "Optional. Corpus to search: 'quarkus' (default), 'drama' (Shakespeare), or 'auto' to"
                    + " let the router choose. Omit for Quarkus.";

    private static final String MD_SOURCES_HEADER = "\n\n**Sources:**\n";
    private static final String MD_CITATION_DOT = ". ";
    private static final String MD_URL_SEPARATOR = " — ";

    /** Folger Through Line Number, surfaced for drama citations (null on Quarkus). */
    private static final String MD_FTLN = " · FTLN ";

    /** Matches {@code @Max} on {@link com.devrag.common.QueryRequest#topK()}. */
    private static final int MAX_TOP_K = 50;

    private final RagService ragService;
    private final ChatClient chatClient;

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
            @McpToolParam(description = PARAM_CORPUS_DESCRIPTION, required = false)
                    @Nullable String corpus,
            McpMeta meta) {

        return McpCorrelation.withCorrelationId(
                meta.meta(),
                correlationId -> {
                    // Per-request audit line at INFO so cloud logs show the query without DEBUG.
                    log.info("answer_question query='{}' corpus={} topK={}", query, corpus, topK);
                    var response =
                            ragService.answer(query, normalizeTopK(topK), corpus, chatClient);
                    log.debug(
                            "answer_question correlationId={} chunks={} citations={}",
                            correlationId,
                            response.metadata().chunksRetrieved(),
                            response.citations().size());
                    return toMarkdown(response);
                });
    }

    private static @Nullable Integer normalizeTopK(@Nullable Integer topK) {
        if (topK == null) {
            return null;
        }
        return Math.clamp(topK, 1, MAX_TOP_K);
    }

    private static String toMarkdown(QueryResponse response) {
        var sb = new StringBuilder(response.answer());
        var citations = response.citations();

        if (!citations.isEmpty()) {
            sb.append(MD_SOURCES_HEADER);

            for (var c : citations) {
                sb.append(c.id()).append(MD_CITATION_DOT).append(c.title());
                if (c.ftln() != null) {
                    sb.append(MD_FTLN).append(c.ftln());
                }
                if (!c.url().isBlank()) {
                    sb.append(MD_URL_SEPARATOR).append(c.url());
                }
                sb.append('\n');
            }
        }
        return sb.toString().stripTrailing();
    }
}
