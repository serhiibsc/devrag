package com.devrag.api.mcp;

import com.devrag.agent.RagRetrievalProperties;
import com.devrag.common.CorpusIds;
import com.devrag.common.Snippets;
import com.devrag.retrieval.FilterSpec;
import com.devrag.retrieval.RetrievalService;
import com.devrag.retrieval.RetrievedChunk;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import jakarta.annotation.PostConstruct;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Registers the {@code search_docs} tool on the starter's auto-configured {@link McpSyncServer}
 * using the bare {@code io.modelcontextprotocol:mcp} SDK.
 *
 * <p>{@code search_docs} emits a JSON array for programmatic consumers, whereas {@code
 * answer_question} emits Markdown.
 */
@Slf4j
@Configuration
class BareMcpToolRegistrar {

    private static final String TOOL_NAME = "search_docs";
    private static final String TOOL_DESCRIPTION =
            """
        Search a DevRAG corpus (Quarkus docs or Shakespeare drama) and return the
        top matching chunks as a JSON array of {title, snippet, url, score, chunk_id};
        drama chunks additionally carry {play, character, ftln} (ftln = the Folger
        Through Line Number of the speech head — the citation anchor).
        Intended for programmatic/multi-hop use; for a synthesized
        natural-language answer use answer_question.""";

    private static final String ARG_QUERY = "query";
    private static final String ARG_QUERY_DESCRIPTION =
            "Natural-language search query over the selected corpus.";
    private static final String ARG_CORPUS = "corpus";
    private static final String ARG_CORPUS_DESCRIPTION =
            "Optional. Corpus to search: 'quarkus' (default) or 'drama' (Shakespeare).";
    private static final String ERROR_QUERY_REQUIRED = "'query' is required";

    private static final String FIELD_TITLE = "title";
    private static final String FIELD_SNIPPET = "snippet";
    private static final String FIELD_URL = "url";
    private static final String FIELD_SCORE = "score";
    private static final String FIELD_CHUNK_ID = "chunk_id";
    private static final String FIELD_PLAY = "play";
    private static final String FIELD_CHARACTER = "character";
    private static final String FIELD_FTLN = "ftln";
    private static final String META_FTLN_START = "ftln_start";

    private static final String SCHEMA_KEY_TYPE = "type";
    private static final String SCHEMA_KEY_PROPERTIES = "properties";
    private static final String SCHEMA_KEY_DESCRIPTION = "description";
    private static final String SCHEMA_KEY_REQUIRED = "required";
    private static final String SCHEMA_TYPE_OBJECT = "object";
    private static final String SCHEMA_TYPE_STRING = "string";

    private static final Map<String, Object> INPUT_SCHEMA =
            Map.of(
                    SCHEMA_KEY_TYPE,
                    SCHEMA_TYPE_OBJECT,
                    SCHEMA_KEY_PROPERTIES,
                    Map.of(
                            ARG_QUERY,
                            Map.of(
                                    SCHEMA_KEY_TYPE,
                                    SCHEMA_TYPE_STRING,
                                    SCHEMA_KEY_DESCRIPTION,
                                    ARG_QUERY_DESCRIPTION),
                            ARG_CORPUS,
                            Map.of(
                                    SCHEMA_KEY_TYPE,
                                    SCHEMA_TYPE_STRING,
                                    SCHEMA_KEY_DESCRIPTION,
                                    ARG_CORPUS_DESCRIPTION)),
                    SCHEMA_KEY_REQUIRED,
                    List.of(ARG_QUERY));

    private static final String META_SOURCE = "source";
    private static final String DEFAULT_TITLE = "Quarkus Documentation";
    private static final String EMPTY = "";

    private final McpSyncServer mcpSyncServer;
    private final RetrievalService retrievalService;
    private final JsonMapper jsonMapper;
    private final RagRetrievalProperties props;

    BareMcpToolRegistrar(
            McpSyncServer mcpSyncServer,
            RetrievalService retrievalService,
            JsonMapper jsonMapper,
            RagRetrievalProperties props) {
        this.mcpSyncServer = mcpSyncServer;
        this.retrievalService = retrievalService;
        this.jsonMapper = jsonMapper;
        this.props = props;
    }

    @PostConstruct
    void registerSearchDocs() {
        var tool = Tool.builder(TOOL_NAME, INPUT_SCHEMA).description(TOOL_DESCRIPTION).build();
        var toolSpec = SyncToolSpecification.builder().tool(tool).callHandler(this::handle).build();
        mcpSyncServer.addTool(toolSpec);

        log.info("Registered bare-SDK MCP tool '{}'", TOOL_NAME);
    }

    private CallToolResult handle(McpSyncServerExchange exchange, CallToolRequest request) {
        return McpCorrelation.withCorrelationId(
                request.meta(),
                correlationId -> {
                    var queryArg = request.arguments().get(ARG_QUERY);
                    if (queryArg == null || queryArg.toString().isBlank()) {
                        return CallToolResult.builder()
                                .addTextContent(ERROR_QUERY_REQUIRED)
                                .isError(true)
                                .build();
                    }

                    var corpusArg = request.arguments().get(ARG_CORPUS);
                    String corpus =
                            corpusArg == null || corpusArg.toString().isBlank()
                                    ? CorpusIds.DEFAULT
                                    : corpusArg.toString();

                    var chunks =
                            retrievalService.retrieve(
                                    queryArg.toString(),
                                    props.topK(),
                                    props.similarityThreshold(),
                                    corpus,
                                    FilterSpec.none());

                    log.debug(
                            "search_docs correlationId={} corpus={} results={}",
                            correlationId,
                            corpus,
                            chunks.size());

                    return CallToolResult.builder().addTextContent(toJson(chunks)).build();
                });
    }

    private String toJson(List<RetrievedChunk> chunks) {
        int snippetMax = props.snippetMaxChars();
        var results = chunks.stream().map(chunk -> toResult(chunk, snippetMax)).toList();
        return jsonMapper.writeValueAsString(results);
    }

    static Map<String, Object> toResult(RetrievedChunk chunk, int snippetMax) {
        var meta = chunk.metadata();
        var result = new LinkedHashMap<String, Object>();

        result.put(FIELD_TITLE, meta.getOrDefault(FIELD_TITLE, DEFAULT_TITLE));
        result.put(FIELD_SNIPPET, Snippets.truncate(chunk.text(), snippetMax));
        result.put(FIELD_URL, meta.getOrDefault(META_SOURCE, EMPTY));
        result.put(FIELD_SCORE, chunk.score());
        result.put(FIELD_CHUNK_ID, chunk.id());
        // Drama citation anchors, server-hydrated from the chunk payload (mirrors Citation.ftln).
        // Without them an MCP host concludes "FTLN isn't indexed" and fills the gap from its own
        // memory — the exact laundering anti-pattern search_docs exists to avoid (observed
        // 2026-07-08: host quoted FTLN 529 "from external scholarship"; the corpus says 531).
        putIfPresent(result, FIELD_PLAY, meta.get(FIELD_PLAY));
        putIfPresent(result, FIELD_CHARACTER, meta.get(FIELD_CHARACTER));
        putIfPresent(result, FIELD_FTLN, meta.get(META_FTLN_START));

        return result;
    }

    private static void putIfPresent(
            Map<String, Object> result, String key, @Nullable Object value) {
        if (value != null) {
            result.put(key, value);
        }
    }
}
