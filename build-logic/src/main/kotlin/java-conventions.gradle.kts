import net.ltgt.gradle.errorprone.CheckSeverity
import net.ltgt.gradle.errorprone.errorprone
import org.gradle.api.artifacts.VersionCatalogsExtension

plugins {
    java
    id("org.springframework.boot")
    id("io.spring.dependency-management")
    id("com.diffplug.spotless")
    id("net.ltgt.errorprone")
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

dependencies {
    "errorprone"(catalog.findLibrary("errorprone-core").get())
    "errorprone"(catalog.findLibrary("nullaway").get())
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

// NullAway-only: Error Prone's other checks (its JavaDoc ones) crash on Lombok-generated code under JDK 25.
tasks.withType<JavaCompile>().configureEach {
    val isMain = name == "compileJava"
    options.errorprone {
        isEnabled.set(isMain)
        disableAllChecks.set(true)
        check("NullAway", CheckSeverity.ERROR)
        option("NullAway:JSpecifyMode", "true")
        option("NullAway:OnlyNullMarked", "true")
        option(
            "NullAway:ExcludedFieldAnnotations",
            listOf(
                "org.springframework.beans.factory.annotation.Value",
                "org.springframework.beans.factory.annotation.Autowired",
                "org.mockito.Mock",
            ).joinToString(","),
        )
    }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform {
        // Eval boots full contexts against live infra (Ollama/Qdrant), so it is local-only.
        // The @Tag alone does not exclude — opt in with -PrunEval.
        if (!project.hasProperty("runEval")) {
            excludeTags("eval")
        }
    }

    System.getProperties().stringPropertyNames().filter { it.startsWith("eval.") }.forEach {
        systemProperty(it, System.getProperty(it))
    }
}
