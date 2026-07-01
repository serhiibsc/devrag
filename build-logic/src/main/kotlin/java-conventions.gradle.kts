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

// NullAway null-safety enforcement. disableAllChecks() so ONLY NullAway runs — this avoids Error
// Prone's whole suite (notably the JavaDoc checks that crash on Lombok-generated code under JDK 25).
// JSpecifyMode + OnlyNullMarked read our @NullMarked package-infos for scope. ExcludedFieldAnnotations
// keep Spring/Mockito-injected fields from tripping the field-initialization check. Main only —
// test code is not analyzed (mocks/fixtures are noisy and not part of the contract).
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
    // JEP 396: Error Prone needs access to internal javac APIs on JDK 16+.
    options.isFork = true
    options.forkOptions.jvmArgs!!.addAll(
        listOf(
            "--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.main=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.model=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.parser=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.processing=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED",
            "--add-opens=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED",
            "--add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED",
        ),
    )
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
    // Forward eval.* system properties (eval.date — ResultsWriter.requireDate / D9.4 — eval.arm3,
    // …) to the forked test JVM, which does not inherit the Gradle JVM's -D system properties.
    System.getProperties().stringPropertyNames().filter { it.startsWith("eval.") }.forEach {
        systemProperty(it, System.getProperty(it))
    }
}
