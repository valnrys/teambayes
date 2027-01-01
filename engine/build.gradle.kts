import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    // Compile with JDK 21 but target Java 17 bytecode and the Java 17 API.
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.add("-Xjdk-release=17")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

// The engine has no dependencies beyond the Kotlin standard library.
// Test-only dependencies are listed below; nothing goes in `implementation`.
dependencies {
    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.serialization.json)
}

// AppVersion (the build logic that turns a version name into the app's versionCode) lives in
// buildSrc. To test that very file without making one folder a source root of two modules,
// a Sync task copies just that file into this module's build folder, and only that copy is
// a test source root.
val copyAppVersionForTest = tasks.register<Sync>("copyAppVersionForTest") {
    from("../buildSrc/src/main/kotlin/AppVersion.kt")
    into(layout.buildDirectory.dir("generated/appversion/kotlin"))
}
kotlin.sourceSets.named("test") {
    kotlin.srcDir(copyAppVersionForTest)
}

tasks.test {
    useJUnitPlatform()
}
