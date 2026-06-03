package com.devrag.agent;

import com.devrag.agent.internal.CitationHydrator;
import com.devrag.agent.internal.LlmRagAnswer;
import com.devrag.agent.internal.PreRetrievalClassificationAdvisor;
// RoutingKeys is in the same package; explicit import not required, but referenced via fully
// qualified name in javadoc to avoid ambiguity. Code body uses RoutingKeys.* directly.
import com.devrag.common.Mdc;
import com.devrag.common.MultihopMetadata;
import com.devrag.common.QueryRequest;
import com.devrag.common.QueryResponse;
import com.devrag.common.ResponseMetadata;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class RagService {

    private static final String PARSE_FAILED_WARNING = "structured-output-parse-failed";
    private static final BeanOutputConverter<LlmRagAnswer> CONVERTER =
            new BeanOutputConverter<>(LlmRagAnswer.class);

    private final ChatClient chatClient;
    private final RetrievalAugmentationAdvisor ragAdvisor;
    private final PreRetrievalClassificationAdvisor classificationAdvisor;
    private final CitationHydrator citationHydrator;
    private final String systemPrompt;
    private final String model;
    private final String quarkusRef;

    public RagService(
            ChatClient.Builder chatClientBuilder,
            RetrievalAugmentationAdvisor ragAdvisor,
            PreRetrievalClassificationAdvisor classificationAdvisor,
            CitationHydrator citationHydrator,
            @Value("classpath:prompts/rag-system.md") Resource systemPromptResource,
            @Value("${spring.ai.anthropic.chat.model}") String model,
            @Value("${quarkus.docs.ref}") String quarkusRef) {
        this.chatClient = chatClientBuilder.build();
        this.ragAdvisor = ragAdvisor;
        this.classificationAdvisor = classificationAdvisor;
        this.citationHydrator = citationHydrator;
        // Render the static part of the prompt once, substituting the format placeholder with
        // BeanOutputConverter's JSON schema. String.replace is used instead of PromptTemplate
        // because the schema text contains brace characters that PromptTemplate would misparse.
        this.systemPrompt = load(systemPromptResource).replace("{format}", CONVERTER.getFormat());
        this.model = model;
        this.quarkusRef = quarkusRef;
    }

    /** Convenience overload (e.g. the {@code answer_question} MCP tool). */
    public QueryResponse answer(String query, @Nullable Integer topK) {
        return answer(new QueryRequest(query, topK));
    }

    public QueryResponse answer(QueryRequest request) {
        // Documents come back via ChatResponse metadata; the multi-hop summary rides the
        // ChatClientResponse advisor context (the retriever writes the counts, RAA preserves them).
        var rag = timed(() -> callLlm(request));
        ChatClientResponse clientResponse = rag.value();
        ChatResponse chatResponse = clientResponse.chatResponse();
        var documents = extractDocuments(chatResponse);
        var parsed = parse(chatResponse);
        var hydration =
                timed(() -> citationHydrator.hydrate(parsed.citedSourceIndices(), documents));
        MultihopMetadata multihop = multihopMetadataOf(clientResponse.context());

        String queryId = correlationId();
        log.debug(
                "answer queryId={} chunks={} citations={} ragMs={} hydrationMs={} multihop={}",
                queryId,
                documents.size(),
                hydration.value().size(),
                rag.millis(),
                hydration.millis(),
                multihop != null);

        return new QueryResponse(
                queryId,
                parsed.answer(),
                hydration.value(),
                new ResponseMetadata(
                        model,
                        documents.size(),
                        rag.millis(),
                        hydration.millis(),
                        quarkusRefOf(documents),
                        parsed.warnings(),
                        multihop));
    }

    /**
     * Runs the advised call (classification → RAA). Returns {@link ChatClientResponse} (not just
     * {@link ChatResponse}) for its post-chain advisor context, which carries the multi-hop counts.
     * An explicit request {@code topK} is pre-written to the context so the advisor skips classify.
     */
    private ChatClientResponse callLlm(QueryRequest request) {
        Integer topK = request.topK();
        return chatClient
                .prompt()
                .advisors(
                        spec -> {
                            spec.advisors(classificationAdvisor, ragAdvisor);
                            if (topK != null) {
                                spec.param(RoutingKeys.CTX_TOP_K, topK);
                                spec.param(RoutingKeys.CTX_SOURCE, RoutingKeys.SRC_EXPLICIT);
                            }
                        })
                .system(systemPrompt)
                .user(request.query())
                .call()
                .chatClientResponse();
    }

    /** Multi-hop block from the post-chain context, or {@code null} when multi-hop did not run. */
    @SuppressWarnings("unchecked")
    private static @Nullable MultihopMetadata multihopMetadataOf(Map<String, Object> context) {
        if (!Boolean.TRUE.equals(context.get(MultihopKeys.CTX_ENABLED))) {
            return null;
        }
        Object subQueries = context.get(MultihopKeys.CTX_SUB_QUERIES);
        List<String> subs = subQueries instanceof List<?> list ? (List<String>) list : List.of();
        int pre = intOrZero(context.get(MultihopKeys.CTX_PRE_FUSION_COUNT));
        int post = intOrZero(context.get(MultihopKeys.CTX_POST_FUSION_COUNT));
        return new MultihopMetadata(subs, pre, post);
    }

    private static int intOrZero(@Nullable Object value) {
        return value instanceof Integer i ? i : 0;
    }

    private List<Document> extractDocuments(ChatResponse response) {
        Object docs =
                response.getMetadata()
                        .getOrDefault(RetrievalAugmentationAdvisor.DOCUMENT_CONTEXT, List.of());
        return docs instanceof List<?> list
                ? list.stream().map(Document.class::cast).toList()
                : List.of();
    }

    /** Parses the structured LLM output, degrading to the raw text on malformed JSON. */
    private ParsedAnswer parse(ChatResponse response) {
        String raw = response.getResult().getOutput().getText();
        try {
            LlmRagAnswer answer = CONVERTER.convert(raw);
            return new ParsedAnswer(answer.answer(), answer.citedSourceIndices(), List.of());
        } catch (RuntimeException e) {
            log.warn("{}: {}", PARSE_FAILED_WARNING, e.getMessage());
            return new ParsedAnswer(raw, List.of(), List.of(PARSE_FAILED_WARNING));
        }
    }

    private String quarkusRefOf(List<Document> documents) {
        return documents.stream()
                .findFirst()
                .map(d -> (String) d.getMetadata().getOrDefault("quarkus_ref", quarkusRef))
                .orElse(quarkusRef);
    }

    private static String correlationId() {
        return Optional.ofNullable(MDC.get(Mdc.CORRELATION_ID))
                .orElseGet(() -> UUID.randomUUID().toString());
    }

    private static String load(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot load " + resource.getFilename(), e);
        }
    }

    private static <T> Timed<T> timed(Supplier<T> action) {
        long start = System.nanoTime();
        T value = action.get();
        return new Timed<>(value, (System.nanoTime() - start) / 1_000_000);
    }

    private record Timed<T>(T value, long millis) {}

    private record ParsedAnswer(
            String answer, List<Integer> citedSourceIndices, List<String> warnings) {}
}
