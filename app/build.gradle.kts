import com.android.build.api.artifact.SingleArtifact
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

plugins {
    alias(libs.plugins.android.application)
    // Kotlin support is built into the Android Gradle Plugin since 9.0, so there is no
    // `org.jetbrains.kotlin.android` plugin here. Compose still needs its compiler plugin.
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room)
}

// ---------------------------------------------------------------------------------------
// Version. The single source of truth is `versionName` (major.minor.patch, e.g. "0.1.0").
// versionCode, which Google Play needs to go up with every upload, is derived from it as
// major * 10000 + minor * 100 + patch, so it can't be forgotten or mistyped. To publish
// another build, bump versionName; Play rejects an upload whose versionCode isn't higher.
// Limits: minor and patch must stay below 100.
// ---------------------------------------------------------------------------------------
val appVersionName = "0.1.0"
val appVersionCode = appVersionName.split(".").map { it.toInt() }.let { (major, minor, patch) ->
    require(minor < 100 && patch < 100) { "versionName parts must stay below 100" }
    major * 10_000 + minor * 100 + patch
}

// Names the outputs `teambayes-<version>-<variant>.apk/.aab` (e.g. teambayes-0.1.0-release.apk).
base.archivesName.set("teambayes-$appVersionName")

// ---------------------------------------------------------------------------------------
// Release signing. The key never lives in the repo. It is read from Gradle properties,
// normally in ~/.gradle/gradle.properties (outside the repo) or given with -P on the
// command line; see docs/release.md. With no key, everything still configures, debug
// builds and tests are unaffected, `assembleRelease` makes an unsigned APK (named
// ...-release-unsigned.apk, handy for checking size), and `bundleRelease` stops with a
// plain-English message, because an unsigned bundle can't be uploaded to Play.
// ---------------------------------------------------------------------------------------
val signingKeys = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
    .associateWith { providers.gradleProperty("teambayes.signing.$it").orNull }
val hasSigningKey = signingKeys.values.all { !it.isNullOrBlank() }

// Room writes each database version's schema as JSON here. The files are committed, and
// the migration tests (src/androidTest) read them to open old versions of the database.
room3 {
    schemaDirectory("$projectDir/schemas")
}

android {
    namespace = "io.github.valnrys.teambayes"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.valnrys.teambayes"
        minSdk = 26
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
        // Runs instrumented tests with an in-memory database, never the real one: see
        // TeamBayesTestRunner in src/androidTest.
        testInstrumentationRunner = "io.github.valnrys.teambayes.TeamBayesTestRunner"
    }

    // Java 17 bytecode, matching :engine. Kotlin follows this setting automatically.
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        if (hasSigningKey) {
            create("release") {
                storeFile = file(signingKeys.getValue("storeFile")!!)
                storePassword = signingKeys.getValue("storePassword")
                keyAlias = signingKeys.getValue("keyAlias")
                keyPassword = signingKeys.getValue("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // R8 shrinks and renames the code; resource shrinking drops unused resources.
            // Rules for what R8 must keep are in proguard-rules.pro.
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasSigningKey) signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        compose = true
        // Generates BuildConfig, whose DEBUG flag hides the debug-only "Load sample players"
        // button from release builds.
        buildConfig = true
    }
}

dependencies {
    implementation(project(":engine"))

    // The BOM picks matching versions for every Compose library listed without one.
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.core.ktx)
    // Drag-to-reorder for the first-run ranking list. It declares no permissions of its own.
    implementation(libs.reorderable)

    // On-device storage: Room 3 (code generated by KSP) on the bundled SQLite driver.
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.sqlite.bundled)
    ksp(libs.androidx.room.compiler)

    // JVM unit tests (app/src/test).
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    // Instrumented tests, which run on a phone (app/src/androidTest).
    androidTestImplementation(libs.androidx.room.testing)
    // JSON for backup files (data/backup), through its tree API only: no compiler plugin,
    // no reflection. It declares no permissions. MigrationTestHelper needs this newer
    // version too, and androidTest must resolve to the same versions as the app.
    implementation(libs.kotlinx.serialization.json)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.espresso.core)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// ---------------------------------------------------------------------------------------
// Privacy guard: TeamBayes is an offline app and must never be able to reach the network.
// ---------------------------------------------------------------------------------------

/**
 * Fails the build if the final merged manifest asks for any permission that is not
 * allowed, and passes the manifest through unchanged otherwise.
 *
 * This is an allowlist, not a blocklist: a new permission (INTERNET, or anything else) must
 * be audited by a person and added here on purpose. We do not strip permissions with
 * `tools:node="remove"` in the manifest, because that would hide a library's request.
 *
 * The task sits *inside* the manifest pipeline (it transforms MERGED_MANIFEST), so every
 * build step that uses the merged manifest, such as `assembleRelease`, `bundleRelease`,
 * and `installDebug`, runs it first. Checking only on `check` would not
 * stop a release build.
 */
abstract class VerifyPermissions : DefaultTask() {

    /** The merged manifest of one build variant, supplied by the Android Gradle Plugin. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val inputManifest: RegularFileProperty

    /** Where the (unchanged) manifest is copied, for later build steps to use. */
    @get:OutputFile
    abstract val outputManifest: RegularFileProperty

    /** The only permissions allowed. */
    @get:Input
    abstract val allowed: SetProperty<String>

    @TaskAction
    fun verify() {
        val manifest = inputManifest.get().asFile
        val requested = readPermissions(manifest)
        logger.lifecycle("Permissions in merged manifest: " + requested.map { it.name }.sorted().ifEmpty { listOf("(none)") })

        val unexpected = requested.filter { it.name !in allowed.get() }
        if (unexpected.isNotEmpty()) {
            val list = unexpected.joinToString("; ") { "${it.name} (in <${it.tag}>)" }
            throw GradleException(
                "Merged manifest requests permission(s) that are not on the allowlist: $list. " +
                    "TeamBayes must stay offline. Audit it: the merger report " +
                    "app/build/outputs/logs/manifest-merger-<variant>-report.txt names the " +
                    "library that added it. If it is really needed, add it to the allowlist in app/build.gradle.kts."
            )
        }
        manifest.copyTo(outputManifest.get().asFile, overwrite = true)
    }

    /** One permission request: its name and the manifest tag it came from. */
    private data class Permission(val name: String, val tag: String)

    /** Reads every `<uses-permission>` and `<uses-permission-sdk-23>` in [manifest]. */
    private fun readPermissions(manifest: File): List<Permission> {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        // A manifest is trusted, but be strict anyway: no DOCTYPE, so no external entities.
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        val document = factory.newDocumentBuilder().parse(manifest)
        val androidNamespace = "http://schemas.android.com/apk/res/android"

        // `uses-permission-sdk-23` is the same request, limited to Android 6.0 and later.
        return listOf("uses-permission", "uses-permission-sdk-23").flatMap { tag ->
            val nodes = document.getElementsByTagName(tag)
            (0 until nodes.length)
                .map { (nodes.item(it) as Element).getAttributeNS(androidNamespace, "name") }
                // A request with no name is suspicious, so it fails the build too.
                .map { Permission(it.ifBlank { "<missing android:name>" }, tag) }
        }
    }
}

// Insert the guard into each app variant's manifest pipeline (debug and release), and into
// the instrumented-test APK's manifest, which has its own pipeline. The guard transforms the
// merged manifest, so it runs before anything that packages that manifest into an APK.
androidComponents.onVariants { variant ->
    val variantName = variant.name.replaceFirstChar { it.uppercase() }
    val verify = tasks.register<VerifyPermissions>("verifyAllowedPermissions$variantName") {
        group = "verification"
        description = "Fails if the ${variant.name} merged manifest has a permission not on the allowlist."
        allowed.set(variant.applicationId.map { listOf("$it.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION") })
    }
    variant.artifacts
        .use(verify)
        .wiredWithFiles(VerifyPermissions::inputManifest, VerifyPermissions::outputManifest)
        .toTransform(SingleArtifact.MERGED_MANIFEST)

    variant.androidTest?.let { test ->
        val verifyTest = tasks.register<VerifyPermissions>("verifyAllowedPermissions${variantName}AndroidTest") {
            group = "verification"
            description = "Fails if the ${variant.name} androidTest merged manifest has a permission not on its allowlist."
            // The test libraries (Espresso, via the Compose UI test rule) ask for REORDER_TASKS so
            // tests can bring their activity to the front. It exists only in the test APK, which
            // is never shipped. Nothing else is allowed, and INTERNET certainly isn't.
            allowed.set(listOf("android.permission.REORDER_TASKS"))
        }
        test.artifacts
            .use(verifyTest)
            .wiredWithFiles(VerifyPermissions::inputManifest, VerifyPermissions::outputManifest)
            .toTransform(SingleArtifact.MERGED_MANIFEST)
    }
}

// A release bundle can only go to Google Play if it is signed, so refuse to build an
// unsigned one, and say how to fix it. (Unsigned release *APKs* are allowed, for size checks.)
val requireReleaseSigningKey by tasks.registering {
    group = "verification"
    description = "Fails with instructions if the release signing key isn't configured."
    val missing = signingKeys.filterValues { it.isNullOrBlank() }.keys.map { "teambayes.signing.$it" }
    val keystore = signingKeys["storeFile"]
    doLast {
        if (missing.isNotEmpty()) {
            throw GradleException(
                "Can't build a signed release: these Gradle properties are not set: " +
                    missing.joinToString() + ". Put all four (teambayes.signing.storeFile, " +
                    "storePassword, keyAlias, keyPassword) in ~/.gradle/gradle.properties, " +
                    "outside the repo. docs/release.md explains how to create the key."
            )
        }
        if (!file(keystore!!).isFile) {
            throw GradleException("The keystore named by teambayes.signing.storeFile does not exist: $keystore")
        }
    }
}
tasks.matching { it.name == "bundleRelease" || it.name == "packageReleaseBundle" }
    .configureEach { dependsOn(requireReleaseSigningKey) }
