package com.devrag.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class QuarkusConfigDocsSourceTest {

    private static final QuarkusDocsProperties PROPS =
            new QuarkusDocsProperties("3.36.0", List.of("_"));
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void loadsConfigSections_asPerPropertyDocSections(@TempDir Path dir) throws IOException {
        var jsonl = dir.resolve("config-reference.jsonl");
        Files.writeString(
                jsonl,
                "{\"section\":\"quarkus-vertx-http\",\"title\":\"vertx http\","
                        + "\"url\":\"https://quarkus.io/guides/all-config\",\"properties\":["
                        + "{\"anchor\":\"quarkus-vertx-http_quarkus-http-port\","
                        + "\"text\":\"quarkus.http.port The HTTP port int 8080\"},"
                        + "{\"anchor\":\"quarkus-vertx-http_quarkus-http-host\","
                        + "\"text\":\"quarkus.http.host The HTTP host string 0.0.0.0\"}]}\n"
                        + "{\"section\":\"quarkus-datasource\",\"title\":\"datasource\","
                        + "\"url\":\"https://quarkus.io/guides/all-config\",\"properties\":["
                        + "{\"anchor\":\"quarkus-datasource_quarkus-datasource-jdbc-url\","
                        + "\"text\":\"quarkus.datasource.jdbc.url the JDBC url\"}]}\n",
                StandardCharsets.UTF_8);

        var docs = new QuarkusConfigDocsSource(jsonl, PROPS, json).load();

        assertThat(docs).hasSize(2);
        var http = docs.get(0);
        // source is the fragment-less base; the Chunker appends #<anchor> per property.
        assertThat(http.metadata())
                .containsEntry("file_path", "_config/quarkus-vertx-http.adoc")
                .containsEntry("source", "https://quarkus.io/guides/all-config")
                .containsEntry("quarkus_ref", "3.36.0")
                .containsEntry("sensitivity", "low");
        assertThat((String) http.metadata().get("title")).contains("Quarkus configuration");
        // One DocSection per property (drives one chunk per property, source = base#<anchor>).
        assertThat(http.sections()).hasSize(2);
        assertThat(http.sections().get(0).anchor())
                .isEqualTo("quarkus-vertx-http_quarkus-http-port");
        assertThat(http.sections().get(0).text()).contains("quarkus.http.port").contains("8080");
        // The blank-guard text stays non-blank and mentions the properties.
        assertThat(http.text()).contains("quarkus.http.port");
    }

    @Test
    void missingDataFile_returnsEmpty(@TempDir Path dir) {
        var docs = new QuarkusConfigDocsSource(dir.resolve("absent.jsonl"), PROPS, json).load();

        assertThat(docs).isEmpty();
    }
}
