// Holds the one piece of build logic that is worth a real test: turning a version name into
// a versionCode (AppVersion.kt). The engine module's tests compile and run the same file.
plugins {
    `kotlin-dsl`
}

repositories {
    mavenCentral()
}
