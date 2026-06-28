package com.devrag.api;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Customizes the Springdoc OpenAPI document (title/description/version + servers) for
 * /swagger-ui.html.
 */
@Configuration
class OpenApiConfig {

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
                .servers(
                        List.of(
                                new Server()
                                        .url("https://devrag-api-nc3qcvjf2a-ew.a.run.app")
                                        .description("Cloud Run (production)"),
                                new Server().url("http://localhost:8080").description("Local")));
    }
}
