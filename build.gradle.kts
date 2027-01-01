import io.gitlab.arturbosch.detekt.Detekt
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.kotlin.jpa)
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.spring.dependency.management)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
    jacoco
}

group = "com.spiko.fin"
version = "0.1.0-SNAPSHOT"

// Override Spring Boot 4.1.4 BOM entries for patched transitive libraries:
// - tools.jackson BOM 3.1.9 -> 3.1.10 (CVE-2026-142547)
// - commons-lang3 3.20.0 -> 3.22.0 (prevent springdoc downgrade)
extra["jackson-bom.version"] = libs.versions.jackson.get()
extra["commons-lang3.version"] =
    libs.versions.commons.lang3
        .get()

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

dependencies {
    // Spring Boot 4.1 Core & Modular Starters
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.data.jpa)
    implementation(libs.spring.boot.starter.flyway)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.spring.boot.starter.security)
    implementation(libs.spring.boot.starter.security.oauth2.resource.server)
    implementation(libs.spring.boot.starter.data.redis)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.spring.boot.starter.opentelemetry)
    implementation(libs.spring.boot.starter.aspectj)

    // Kotlin & Jackson 3
    implementation(libs.kotlin.reflect)
    implementation(libs.jackson.module.kotlin)

    // PostgreSQL & Flyway PostgreSQL support
    implementation(libs.flyway.database.postgresql)
    runtimeOnly(libs.postgresql)

    // Observability, Logging, Crypto (Argon2id), UUIDv7, OpenAPI
    implementation(libs.datasource.micrometer.spring.boot)
    implementation(libs.opentelemetry.logback.appender)
    implementation(libs.kotlin.logging)
    implementation(libs.java.uuid.generator)
    implementation(libs.bouncycastle.provider)
    implementation(libs.springdoc.openapi.webmvc.ui)

    // Testing Stack (JUnit 5 + MockK + AssertJ + ArchUnit + Testcontainers)
    testImplementation(libs.spring.boot.starter.test)
    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.starter.security.test)
    testImplementation(libs.spring.boot.testcontainers)
    testImplementation(libs.testcontainers.junit.jupiter)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.mockk)
    testImplementation(libs.archunit.junit5)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        freeCompilerArgs.addAll(
            "-Xjsr305=strict",
            "-Xannotation-default-target=param-property",
        )
    }
}

allOpen {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.MappedSuperclass")
    annotation("jakarta.persistence.Embeddable")
}

tasks.withType<Test> {
    useJUnitPlatform()
    finalizedBy(tasks.jacocoTestReport)
}

// Ktlint code formatting gate
ktlint {
    verbose.set(true)
    outputToConsole.set(true)
}

// Detekt static analysis & code smell gate
detekt {
    buildUponDefaultConfig = true
    allRules = false
    config.setFrom(files("$projectDir/config/detekt/detekt.yml"))
    parallel = true
}

// Spring Dependency Management forces Kotlin 2.3.21 onto all configurations; keep Detekt's own runtime on its supported version
configurations.matching { it.name == "detekt" }.all {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.kotlin") {
            useVersion(
                io.gitlab.arturbosch.detekt
                    .getSupportedKotlinVersion(),
            )
        }
    }
}

tasks.withType<Detekt>().configureEach {
    jvmTarget = "21"
    reports {
        html.required.set(true)
        xml.required.set(false)
        txt.required.set(false)
        sarif.required.set(false)
    }
}

// JaCoCo coverage reporting & >=90% gate on all domain and application service logic
jacoco {
    toolVersion = "0.8.13"
}

val logicCoverageIncludes =
    listOf(
        "**/domain/**",
        "**/application/service/**",
    )

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
}

tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.jacocoTestReport)
    classDirectories.setFrom(
        files(
            classDirectories.files.map {
                fileTree(it) {
                    include(logicCoverageIncludes)
                }
            },
        ),
    )
    violationRules {
        rule {
            limit {
                counter = "LINE"
                value = "COVEREDRATIO"
                minimum = "0.90".toBigDecimal()
            }
        }
    }
}

tasks.named<Jar>("jar") {
    enabled = false
}

tasks.named("check") {
    dependsOn(tasks.jacocoTestCoverageVerification)
}
