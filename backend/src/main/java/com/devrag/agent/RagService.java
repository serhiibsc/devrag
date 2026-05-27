package com.devrag.agent;

import com.devrag.agent.internal.CitationHydrator;
import com.devrag.agent.internal.LlmRagAnswer;
import com.devrag.common.Mdc;
import com.devrag.common.QueryRequest;
import com.devrag.common.QueryResponse;
import com.devrag.common.ResponseMetadata;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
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
    private final CitationHydrator citationHydrator;
    private final String systemPrompt;
    private final String model;
    private final String quarkusRef;

    public RagService(
            ChatClient.Builder chatClientBuilder,
            RetrievalAugmentationAdvisor ragAdvisor,
            CitationHydrator citationHydrator,
            @Value("classpath:prompts/rag-system.md") Resource systemPromptResource,
            @Value("${spring.ai.anthropic.chat.model}") String model,
            @Value("${quarkus.docs.ref}") String quarkusRef) {
        this.chatClient = chatClientBuilder.build();
        this.ragAdvisor = ragAdvisor;
        this.citationHydrator = citationHydrator;
        // Render the static part of the prompt once, substituting the format placeholder with
        // BeanOutputConverter's JSON schema. String.replace is used instead of PromptTemplate
        // because the schema text contains brace characters that PromptTemplate would misparse.
        this.systemPrompt = load(systemPromptResource).replace("{format}", CONVERTER.getFormat());
        this.model = model;
        this.quarkusRef = quarkusRef;
    }

    /**
     * Convenience overload for callers holding a raw query + optional topK (e.g. the {@code
     * answer_question} MCP tool). Delegates to {@link #answer(QueryRequest)} so the full Day-3 RAG
     * pipeline — RAA retrieval, structured output, citation hydration — is reused unchanged.
     *
     * <p>NOTE: per-request {@code topK} is not yet honored by retrieval. The RAA {@code
     * DocumentRetriever} uses the fixed {@code app.rag.top-k} value, so {@code topK} is carried
     * through {@link QueryRequest} but does not change retrieval depth. This matches the REST
     * path's current behavior; wiring topK into retrieval is a separate (Day 5/6) concern.
     */
    public QueryResponse answer(String query, @Nullable Integer topK) {
        return answer(new QueryRequest(query, topK));
    }

    public QueryResponse answer(QueryRequest request) {
        // RAA runs retrieval + LLM inside .call(); we time the whole advised call (ragMs) and the
        // citation hydration (hydrationMs). Documents are returned via ChatResponse metadata.
        var rag = timed(() -> callLlm(request.query()));
        var documents = extractDocuments(rag.value());
        var parsed = parse(rag.value());
        var hydration =
                timed(() -> citationHydrator.hydrate(parsed.citedSourceIndices(), documents));

        String queryId = correlationId();
        log.debug(
                "answer queryId={} chunks={} citations={} ragMs={} hydrationMs={}",
                queryId,
                documents.size(),
                hydration.value().size(),
                rag.millis(),
                hydration.millis());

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
                        parsed.warnings()));
    }

    private ChatResponse callLlm(String query) {
        return chatClient
                .prompt()
                .advisors(ragAdvisor)
                .system(systemPrompt)
                .user(query)
                .call()
                .chatResponse();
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
