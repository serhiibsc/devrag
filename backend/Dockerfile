# Runtime-only image: the bootJar is built by the CI/deploy Gradle step BEFORE Docker (warm caches),
# not rebuilt inside the image — the ~7-min → <1-min pipeline win. Build context = repo root; expects
# a single backend/build/libs/*.jar (`./gradlew :backend:bootJar`; .dockerignore whitelists just it).

# Stage 1: CDS training — boot the context once, exit at onRefresh, archive loaded classes into
# app.jsa for faster Cloud Run cold starts. The default profile can't boot cleanly here, so neutralise
# three build-time-only blockers (runtime unaffected): pin one embedding provider (default
# autoconfigures Ollama + OpenAI → ambiguous), skip the @PostConstruct embed-dim probe (calls the
# API), exclude Kafka autoconfig (dials a broker). `|| true` — the archive is written at JVM exit.
FROM eclipse-temurin:25-jre AS cds
WORKDIR /app
COPY backend/build/libs/*.jar app.jar
RUN java -XX:ArchiveClassesAtExit=app.jsa \
         -Dspring.context.exit=onRefresh \
         -Dspring.ai.model.embedding=openai \
         -Dingest.embed-guard.enabled=false \
         -Dspring.autoconfigure.exclude=org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration \
         -jar app.jar || true

# Stage 2: lean runtime image with the CDS archive.
FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=cds /app/app.jar app.jar
COPY --from=cds /app/app.jsa app.jsa
EXPOSE 8080
ENTRYPOINT ["java", "-XX:SharedArchiveFile=app.jsa", "-jar", "app.jar"]
