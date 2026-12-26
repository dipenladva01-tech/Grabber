plugins {
    id("org.jetbrains.kotlin.jvm") version "2.0.21"
    `maven-publish`
}

group = "com.github.dipenladva01-tech"
version = "1.0.0"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    withSourcesJar()
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

// No third-party code in the library itself; JUnit is only for tests.
dependencies { testImplementation("junit:junit:4.13.2") }

// The rules current at release time ship inside the library, for first use and offline.
tasks.processResources { from("rules/rules.signed") { into("com/linksaver/grabber") } }

tasks.test {
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    inputs.property("live", System.getenv("GRABBER_LIVE") ?: "")
}

publishing { publications { create<MavenPublication>("maven") { from(components["java"]) } } }
