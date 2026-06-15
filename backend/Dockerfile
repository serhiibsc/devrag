# Stage 1: build fat JAR
FROM eclipse-temurin:25-jdk AS builder
WORKDIR /app
COPY gradlew .
COPY gradle gradle
COPY settings.gradle.kts build.gradle.kts ./
COPY build-logic build-logic
COPY backend/build.gradle.kts backend/
COPY backend/src backend/src
RUN chmod +x gradlew && ./gradlew :backend:bootJar --no-daemon -q

# Stage 2: CDS training run (creates app.jsa archive)
FROM eclipse-temurin:25-jre AS cds
WORKDIR /app
COPY --from=builder /app/backend/build/libs/*.jar app.jar
RUN java -XX:ArchiveClassesAtExit=app.jsa \
         -Dspring.context.exit=onRefresh \
         -jar app.jar || true

# Stage 3: lean runtime image with CDS archive
FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=cds /app/app.jar app.jar
COPY --from=cds /app/app.jsa app.jsa
EXPOSE 8080
ENTRYPOINT ["java", "-XX:SharedArchiveFile=app.jsa", "-jar", "app.jar"]
