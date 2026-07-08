plugins {
    id("java-conventions")
    alias(libs.plugins.spring.boot)
}

springBoot {
    mainClass.set("com.devrag.DevRagApplication")
}

// JRuby can't load the bundled asciidoctor gem from Spring Boot's nested BOOT-INF/lib/*.jar (a gem
// inside a jar-in-a-jar isn't a path it can open). requiresUnpack extracts these to a temp dir at
// startup so JRuby sees real files. Only the produce/consume ingest profiles touch asciidoctorj.
tasks.bootJar {
    requiresUnpack("**/asciidoctorj-*.jar", "**/jruby-base-*.jar", "**/jruby-stdlib-*.jar")
}

// Ship only the executable bootJar; disabling the plain jar keeps build/libs to one artifact so the
// image's `COPY backend/build/libs/*.jar` resolves unambiguously.
tasks.named("jar") { enabled = false }

dependencies {
    implementation(platform(libs.spring.ai.bom))
    implementation(platform(libs.spring.modulith.bom))

    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-validation")

    implementation("org.springframework.modulith:spring-modulith-starter-core")

    implementation("org.springframework.ai:spring-ai-starter-model-anthropic")
    implementation("org.springframework.ai:spring-ai-starter-model-openai")
    implementation("org.springframework.ai:spring-ai-starter-model-ollama")

    implementation("org.springframework.ai:spring-ai-starter-vector-store-qdrant")
    implementation(libs.spring.ai.rag)

    implementation("org.springframework.ai:spring-ai-starter-mcp-server")
    implementation("org.springframework.ai:spring-ai-starter-mcp-server-webmvc")

    implementation("org.springframework.ai:spring-ai-starter-model-chat-memory-repository-redis")

    implementation(libs.qdrant.client)

    implementation(libs.asciidoctorj)
    implementation(libs.jsoup)

    implementation(libs.logstash.encoder)

    implementation(libs.springdoc.openapi)

    implementation(libs.mcp.sdk)

    implementation(libs.commons.lang3)
    implementation(libs.commons.collections4)

    // Caffeine: read-through cache for replayed conversation citations (version from the Boot BOM).
    implementation("com.github.ben-manes.caffeine:caffeine")

    implementation("tools.jackson.dataformat:jackson-dataformat-yaml")

    implementation("org.springframework.boot:spring-boot-starter-kafka")
    implementation(libs.resilience4j.retry)
    implementation(libs.resilience4j.ratelimiter)

    compileOnly(libs.lombok)
    annotationProcessor(libs.lombok)
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")

    runtimeOnly("io.micrometer:micrometer-registry-prometheus")

    developmentOnly("org.springframework.boot:spring-boot-devtools")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.springframework.modulith:spring-modulith-test")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-qdrant")
    testImplementation("org.testcontainers:testcontainers-redpanda")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
