package com.devrag.api;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Customizes the Springdoc OpenAPI document (title/description/version + servers) for
 * /swagger-ui.html.
 */
@Configuration
class OpenApiConfig {

    private static final String LOCAL_URL = "http://localhost:8080";

    private final String publicUrl;

    OpenApiConfig(@Value("${app.public-url}") String publicUrl) {
        this.publicUrl = publicUrl;
    }

    @Bean
    OpenAPI devragOpenApi() {
        return new OpenAPI()
                .info(
                        new Info()
                                .title("DevRAG API")
                                .description(
                                        "RAG over the Quarkus documentation: broad-vs-specific query"
                                                + " routing, multi-hop retrieval, and source-aware"
                                                + " synthesis with server-hydrated citations. The same"
                                                + " engine is exposed as an MCP server (stdio +"
                                                + " Streamable HTTP).")
                                .version("1.0.1"))
                .servers(servers());
    }

    /**
     * The deployed origin comes from {@code app.public-url} (env-injected on Cloud Run), so no
     * deployment URL is hardcoded here. Off-cloud it defaults to the local server, which would
     * otherwise be listed twice.
     */
    private List<Server> servers() {
        var local = new Server().url(LOCAL_URL).description("Local");
        return LOCAL_URL.equals(publicUrl)
                ? List.of(local)
                : List.of(new Server().url(publicUrl).description("Cloud Run (production)"), local);
    }
}
