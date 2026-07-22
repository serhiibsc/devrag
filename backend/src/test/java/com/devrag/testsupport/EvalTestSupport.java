package com.devrag.testsupport;

import com.devrag.DevRagApplication;
import com.devrag.eval.ShakespeareGoldenSet;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Shared boot + path scaffolding for the {@code @Tag("eval")} harnesses (Quarkus, Shakespeare,
 * robustness), consolidating the boot / experimentsDir / requireAnthropicKey each hand-rolled.
 * Test-only — never on the prod classpath, and a test-sources package so Modulith {@code verify()}
 * ignores it.
 */
public final class EvalTestSupport {

    private EvalTestSupport() {}

    /**
     * Boots the app for an eval run: no web server, and the prod cosine floor dropped to 0 so
     * ranking metrics see the true top-k (the 0.5 floor is OpenAI-calibrated and would confound the
     * measurement). {@code overrides} are extra {@code key=value} properties; {@code cliArgs} are
     * {@code --arg} command-line properties (a caller may then assert one bound, e.g. hybrid).
     */
    public static ConfigurableApplicationContext bootEval(
            List<String> profiles, Map<String, String> overrides, String... cliArgs) {
        var properties = new ArrayList<String>();
        properties.add("spring.main.web-application-type=none");
        properties.add("app.rag.similarity-threshold=0");
        overrides.forEach((key, value) -> properties.add(key + "=" + value));
        var args = new ArrayList<String>();
        for (var arg : cliArgs) {
            args.add("--" + arg);
        }
        return new SpringApplicationBuilder(DevRagApplication.class)
                .profiles(profiles.toArray(String[]::new))
                .properties(properties.toArray(String[]::new))
                .run(args.toArray(String[]::new));
    }

    /**
     * Fail before the boot if the answer key is missing — else every arm 401s and wastes a minute.
     */
    public static void requireAnthropicKey() {
        var key = System.getenv("ANTHROPIC_API_KEY");
        if (key == null || key.isBlank() || "placeholder".equals(key)) {
            throw new IllegalStateException(
                    "ANTHROPIC_API_KEY is not set — export it before the eval (every arm would 401):"
                            + " export ANTHROPIC_API_KEY=$(grep '^ANTHROPIC_API_KEY=' .env | cut -d= -f2-)");
        }
    }

    /** {@code docs/experiments}, located by walking up from the working directory. */
    public static Path experimentsDir() {
        return ShakespeareGoldenSet.locate("docs/experiments");
    }

    /**
     * A repo-relative path located by walking up from the working directory (tests run from
     * backend/).
     */
    public static Path locate(String relativePath) {
        return ShakespeareGoldenSet.locate(relativePath);
    }
}
