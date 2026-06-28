# Runtime-only image. The bootJar is built BEFORE Docker by the CI/deploy Gradle step — with a warm
# dependency + build cache (gradle/actions/setup-gradle) — instead of re-running Gradle from scratch
# inside the image on every build. That split is the ~7-min → <1-min pipeline win: Docker now only
# copies the jar and trains CDS.
#
# Build context = repo root. Expects backend/build/libs/<bootjar>.jar to already exist — run
# `./gradlew :backend:bootJar` first. The plain library jar is disabled (backend/build.gradle.kts),
# so exactly one jar matches the glob. See .dockerignore (whitelists just the jar).

# Stage 1: CDS training run — boots the context once and exits at onRefresh, archiving loaded
# classes into app.jsa for faster JVM cold starts on Cloud Run. Operates on the prebuilt jar — no
# Gradle here. The default profile alone won't boot cleanly, which would archive almost nothing, so
# we neutralise the three build-time-only blockers: pin ONE embedding provider (the default profile
# autoconfigures Ollama + OpenAI → ambiguous EmbeddingModel), skip the @PostConstruct embed-dim
# probe (it calls the embedding API), and exclude Kafka autoconfig (it dials a broker). These -D
# flags are training-only — runtime is unaffected and the cloud profile already pins
# embedding=openai. `|| true` keeps the build resilient; the archive is written at JVM exit.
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
