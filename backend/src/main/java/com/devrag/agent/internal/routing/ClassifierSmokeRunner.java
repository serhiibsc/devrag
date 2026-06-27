package com.devrag.agent.internal.routing;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Day-5 Step-2 "throwaway smoke" — fires one classifier call at startup and logs the raw response.
 * Profile-gated so it does not run in tests or by default. Enable with {@code
 * --spring.profiles.active=...,classifier-smoke} when manually validating the
 * {@code @Qualifier("classifier")} ChatClient against a real Anthropic key.
 */
@Slf4j
@Component
@Profile("classifier-smoke")
@RequiredArgsConstructor
class ClassifierSmokeRunner implements CommandLineRunner {

    @Qualifier("classifier") private final ChatClient classifierChatClient;

    @Override
    public void run(String... args) {
        String raw = classifierChatClient.prompt().user("Is Quarkus reactive?").call().content();
        log.info("classifier-smoke raw='{}'", raw);
    }
}
