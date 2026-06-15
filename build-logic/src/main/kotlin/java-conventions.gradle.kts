import org.gradle.api.artifacts.VersionCatalogsExtension

plugins {
    java
    id("org.springframework.boot")
    id("io.spring.dependency-management")
    id("com.diffplug.spotless")
    checkstyle
}

val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(
            catalog.findVersion("java").get().requiredVersion.toInt()
        )
    }
}

checkstyle {
    toolVersion = catalog.findVersion("checkstyle").get().requiredVersion
    configFile = rootProject.file("config/checkstyle/checkstyle.xml")
    maxWarnings = 0
}

spotless {
    java {
        target("src/*/java/**/*.java")
        googleJavaFormat(catalog.findVersion("gjf").get().requiredVersion).aosp()
        removeUnusedImports()
        trimTrailingWhitespace()
        endWithNewline()
        formatAnnotations()
    }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform {
        // The eval harness (ADR-018) boots full app contexts against live infra (Ollama/Qdrant +
        // EmbedDimGuard @PostConstruct), so it is local-only — never in CI. Opt in with -PrunEval;
        // otherwise excluded (the @Tag annotation alone does not exclude).
        if (!project.hasProperty("runEval")) {
            excludeTags("eval")
        }
    }
    // Forward the required eval run date (ResultsWriter.requireDate / D9.4) to the forked test JVM,
    // which does not inherit the Gradle JVM's -D system properties.
    System.getProperty("eval.date")?.let { systemProperty("eval.date", it) }
}

