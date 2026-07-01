package com.devrag.ingestion.parse;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class GithubAnchorTest {

    @Test
    void lowercasesAndHyphenatesWords() {
        assertThat(GithubAnchor.slug("When to accept all origins"))
                .isEqualTo("when-to-accept-all-origins");
    }

    @Test
    void dropsPunctuationButKeepsWordHyphenSpace() {
        assertThat(GithubAnchor.slug("CORS: a multi-hop guide (v2)!"))
                .isEqualTo("cors-a-multi-hop-guide-v2");
    }

    @Test
    void collapsesAndTrimsHyphens() {
        assertThat(GithubAnchor.slug("  -- Spaced  out --  ")).isEqualTo("spaced-out");
    }

    @Test
    void keepsUnderscoresAndDigits() {
        assertThat(GithubAnchor.slug("Step 1: quarkus_dev mode"))
                .isEqualTo("step-1-quarkus_dev-mode");
    }
}
