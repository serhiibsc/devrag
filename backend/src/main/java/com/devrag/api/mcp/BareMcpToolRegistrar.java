package com.devrag.api.mcp;

import com.devrag.retrieval.RetrievalService;
import com.devrag.retrieval.RetrievedChunk;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import jakarta.annotation.PostConstruct;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Registers the {@code search_docs} tool on the starter's auto-configured {@link McpSyncServer}
 * using the bare {@code io.modelcontextprotocol:mcp} SDK (ADR-005, ADR-012 D12.3).
 *
 * <p>This class demonstrates manually what {@code spring-ai-starter-mcp-server}'s {@code @McpTool}
 * discovery does for {@link AnswerQuestionMcpTool}: JSON-schema definition, argument
 * deserialization, request-context ({@code _meta}) access, {@link CallToolResult} assembly, and
 * registration/lifecycle — one server, two registration styles. See DESIGN.md §4.
 *
 * <p>Per ADR-012 D12.4 the return shape is asymmetric: {@code search_docs} emits a JSON array for
 * programmatic (Day-6 multi-hop) consumers, whereas {@code answer_question} emits Markdown.
 */
@Slf4j
@Configuration
class BareMcpToolRegistrar {

    private static final String TOOL_NAME = "search_docs";
    private static final String TOOL_DESCRIPTION =
            """
        Search the Quarkus documentation and return the top matching
        chunks as a JSON array of {title, snippet, url, score, chunk_id}.
        Intended for programmatic/multi-hop use; for a synthesized
        natural-language answer use answer_question.""";

    private static final String ARG_QUERY = "query";
    private static final String ARG_QUERY_DESCRIPTION =
            "Natural-language search query over the Quarkus documentation.";
    private static final String ERROR_QUERY_REQUIRED = "'query' is required";

    private static final String FIELD_TITLE = "title";
    private static final String FIELD_SNIPPET = "snippet";
    private static final String FIELD_URL = "url";
    private static final String FIELD_SCORE = "score";
    private static final String FIELD_CHUNK_ID = "chunk_id";

    // JSON Schema structural keywords
    private static final String SCHEMA_KEY_TYPE = "type";
    private static final String SCHEMA_KEY_PROPERTIES = "properties";
    private static final String SCHEMA_KEY_DESCRIPTION = "description";
    private static final String SCHEMA_KEY_REQUIRED = "required";
    private static final String SCHEMA_TYPE_OBJECT = "object";
    private static final String SCHEMA_TYPE_STRING = "string";

    private static final String META_SOURCE = "source";
    private static final String DEFAULT_TITLE = "Quarkus Documentation";
    private static final String SNIPPET_TRUNCATED_SUFFIX = "… (truncated)";
    private static final String EMPTY = "";

    private static final int DEFAULT_TOP_K = 5;
    private static final int SNIPPET_MAX = 200;

    private final McpSyncServer mcpSyncServer;
    private final RetrievalService retrievalService;
    private final JsonMapper jsonMapper;
    private final double similarityThreshold;

    BareMcpToolRegistrar(
            McpSyncServer mcpSyncServer,
            RetrievalService retrievalService,
            JsonMapper jsonMapper,
            @Value("${app.rag.similarity-threshold:0.5}") double similarityThreshold) {
        this.mcpSyncServer = mcpSyncServer;
        this.retrievalService = retrievalService;
        this.jsonMapper = jsonMapper;
        this.similarityThreshold = similarityThreshold;
    }

    /**
     * Builds the tool spec by hand and adds it to the already-built server. {@code mcpSyncServer}
     * is a constructor dependency, so the starter has fully assembled it (with {@code
     * answer_question} already registered) before this runs; {@code addTool} contributes the second
     * tool and fires a tools/list-changed notification.
     */
    @PostConstruct
    void registerSearchDocs() {
        // topK is intentionally NOT a tool argument (Day-4 deferral, see PLAN.md Day 5 DoD): the
        // retriever uses a fixed depth today, so exposing topK would be a lying parameter.
        Tool tool = Tool.builder(TOOL_NAME, inputSchema()).description(TOOL_DESCRIPTION).build();

        mcpSyncServer.addTool(
                SyncToolSpecification.builder().tool(tool).callHandler(this::handle).build());
        log.info("Registered bare-SDK MCP tool '{}'", TOOL_NAME);
    }

    /** JSON Schema for inputs: {@code {query: string (required)}}. */
    private static Map<String, Object> inputSchema() {
        return Map.of(
                SCHEMA_KEY_TYPE,
                SCHEMA_TYPE_OBJECT,
                SCHEMA_KEY_PROPERTIES,
                Map.of(
                        ARG_QUERY,
                        Map.of(
                                SCHEMA_KEY_TYPE,
                                SCHEMA_TYPE_STRING,
                                SCHEMA_KEY_DESCRIPTION,
                                ARG_QUERY_DESCRIPTION)),
                SCHEMA_KEY_REQUIRED,
                List.of(ARG_QUERY));
    }

    private CallToolResult handle(
            io.modelcontextprotocol.server.McpSyncServerExchange exchange,
            CallToolRequest request) {
        return McpCorrelation.withCorrelationId(
                request.meta(),
                correlationId -> {
                    Object queryArg = request.arguments().get(ARG_QUERY);
                    if (queryArg == null || queryArg.toString().isBlank()) {
                        return CallToolResult.builder()
                                .addTextContent(ERROR_QUERY_REQUIRED)
                                .isError(true)
                                .build();
                    }

                    List<RetrievedChunk> chunks =
                            retrievalService.retrieve(
                                    queryArg.toString(), DEFAULT_TOP_K, similarityThreshold);
                    log.debug(
                            "search_docs correlationId={} results={}",
                            correlationId,
                            chunks.size());
                    return CallToolResult.builder().addTextContent(toJson(chunks)).build();
                });
    }

    private String toJson(List<RetrievedChunk> chunks) {
        List<Map<String, Object>> results =
                chunks.stream().map(BareMcpToolRegistrar::toResult).toList();
        return jsonMapper.writeValueAsString(results); // Jackson 3: JacksonException is unchecked
    }

    /** Maps a chunk to the ordered JSON object documented in the tool description. */
    private static Map<String, Object> toResult(RetrievedChunk chunk) {
        Map<String, Object> meta = chunk.metadata();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put(FIELD_TITLE, meta.getOrDefault(FIELD_TITLE, DEFAULT_TITLE));
        result.put(FIELD_SNIPPET, snippet(chunk.text()));
        result.put(FIELD_URL, meta.getOrDefault(META_SOURCE, EMPTY));
        result.put(FIELD_SCORE, chunk.score());
        result.put(FIELD_CHUNK_ID, chunk.id());
        return result;
    }

    private static String snippet(String text) {
        if (text == null) {
            return EMPTY;
        }
        return text.length() <= SNIPPET_MAX
                ? text
                : text.substring(0, SNIPPET_MAX) + SNIPPET_TRUNCATED_SUFFIX;
    }
}
