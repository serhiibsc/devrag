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
    useJUnitPlatform()
}

