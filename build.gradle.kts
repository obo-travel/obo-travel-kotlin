import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Every plugin and library version is pinned, and the resolved versions are
// locked in gradle.lockfile and buildscript-gradle.lockfile. Refresh the
// locks with: gradle dependencies --write-locks
buildscript {
    configurations.classpath {
        resolutionStrategy.activateDependencyLocking()
    }
}

plugins {
    kotlin("jvm") version "2.1.21"
    kotlin("plugin.serialization") version "2.1.21"
    `java-library`
    `maven-publish`
}

group = "com.onebookingonline"
version = "0.1.0"

repositories {
    mavenCentral()
}

dependencyLocking {
    lockAllConfigurations()
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    withSourcesJar()
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// samples/jvm is compiled with the build (and Quickstart runs in the tests
// against the mock server), but it is not part of the published jar.
val samples: SourceSet by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
kotlin.sourceSets.named("samples") {
    kotlin.srcDir("samples/jvm")
}
configurations.named("samplesImplementation") {
    extendsFrom(configurations.implementation.get())
}
configurations.named("samplesRuntimeOnly") {
    extendsFrom(configurations.runtimeOnly.get())
}
sourceSets.test {
    compileClasspath += samples.output
    runtimeClasspath += samples.output
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    // Its types (JsonObject, JsonElement) are part of the public API.
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")

    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}

tasks.test {
    useJUnitPlatform()
    exclude("**/FallbackTest*")
}

// The Android path, proven on the JVM: the same tests run with java.net.http
// hidden, so the client must use its HttpURLConnection transport.
val fallbackTest by tasks.registering(Test::class) {
    description = "Runs FallbackTest with the java.net.http module hidden."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    include("**/FallbackTest*")
    jvmArgs("--limit-modules", "java.base,java.logging,java.management,jdk.httpserver,jdk.unsupported")
}
tasks.check {
    dependsOn(fallbackTest)
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
        }
    }
}
