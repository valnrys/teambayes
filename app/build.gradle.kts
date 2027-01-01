import java.io.StringReader
import java.util.Properties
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
val appVersionCode = try {
    AppVersion.code(appVersionName)
} catch (e: IllegalArgumentException) {
    throw GradleException("${e.message} (appVersionName is near the top of app/build.gradle.kts.)")
}

// Names the outputs `teambayes-<version>-<variant>.apk/.aab` (e.g. teambayes-0.1.0-release.apk).
base.archivesName.set("teambayes-$appVersionName")

// ---------------------------------------------------------------------------------------
// Release signing. The key never lives in the repo. It is read from four Gradle properties,
// which belong in the user-level ~/.gradle/gradle.properties (outside the repo); see
// docs/release.md. Don't pass the passwords with -P: they would sit in shell history and
// in the process list. There is no safe one-off form: use the user-level file.
//
// Debug work (tests, assembleDebug, IDE sync) is never blocked by the signing setup. The
// checks below run only when a release packaging task is going to run:
//   - none set: `assembleRelease` makes an unsigned APK (...-release-unsigned.apk, handy
//     for checking size), and `bundleRelease` stops before compiling, because an unsigned
//     bundle can't go to Play;
//   - some set, or any left empty: any release packaging stops at once and names the missing
//     or empty ones, so a typo can never quietly give an unsigned APK;
//   - all four set: the values must have no stray space, and the keystore must be an
//     existing file. A leading `~/` is expanded (Gradle doesn't do that itself).
// Our own messages never print the keystore path (it holds the local user name). The Android
// Gradle Plugin's own error for a wrong password does print it (checked), so don't publish
// that one.
//
// The one check that always runs: no project property file may hold these keys, because
// the repo is public.
// ---------------------------------------------------------------------------------------
val signingKeys = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
    .associateWith { providers.gradleProperty("teambayes.signing.$it").orNull }

// Fallback only, for a file Properties.load can't read: a property line is a non-comment line
// that starts with the key (`key=value`, `key: value`).
val signingLine = Regex("""^\s*teambayes\.signing\.""")
val projectPropertyFiles = (listOf(rootProject.file("local.properties")) +
    rootProject.allprojects.map { it.file("gradle.properties") }).distinct()
projectPropertyFiles.filter { it.isFile }.forEach { f ->
    // Read it as Gradle would: a byte-order mark is skipped and \uXXXX escapes are decoded, by
    // loading it with java.util.Properties. A file that can't be loaded that way (a broken
    // escape) falls back to scanning its lines.
    val text = f.readText().removePrefix("\uFEFF")
    val offending = try {
        Properties().apply { load(StringReader(text)) }.stringPropertyNames().any { it.startsWith("teambayes.signing.") }
    } catch (_: Exception) {
        text.lines().any { line ->
            val t = line.trimStart()
            !t.startsWith("#") && !t.startsWith("!") && signingLine.containsMatchIn(line)
        }
    }
    if (offending) {
        throw GradleException(
            "${f.relativeTo(rootProject.projectDir)} in the project holds teambayes.signing.* values. Signing details must " +
                "never be in the repo's folder: move them to ~/.gradle/gradle.properties (docs/release.md)."
        )
    }
}

val presentSigningKeys = signingKeys.filterValues { it != null }
val hasSigningKey = signingKeys.values.all { !it.isNullOrBlank() }
val signingStoreFile: File? = signingKeys["storeFile"]?.takeIf { it.isNotBlank() }?.let { raw ->
    val expanded = if (raw.trim() == "~" || raw.trim().startsWith("~/")) System.getProperty("user.home") + raw.trim().removePrefix("~") else raw.trim()
    File(expanded).let { if (it.isAbsolute) it else rootProject.file(expanded) }
}

/** What is wrong with the signing setup, or null if it is unset or fine. Never names the path. */
fun signingProblem(): String? {
    if (presentSigningKeys.isEmpty()) return null
    val missing = signingKeys.keys - presentSigningKeys.keys
    val empty = presentSigningKeys.filterValues { it!!.isBlank() }.keys
    if (missing.isNotEmpty() || empty.isNotEmpty()) {
        return "Release signing is half set up: " +
            (if (missing.isNotEmpty()) "missing " + missing.joinToString { "teambayes.signing.$it" } else "") +
            (if (missing.isNotEmpty() && empty.isNotEmpty()) "; " else "") +
            (if (empty.isNotEmpty()) "empty " + empty.joinToString { "teambayes.signing.$it" } else "") +
            ". Set all four (storeFile, storePassword, keyAlias, keyPassword) or none. See docs/release.md."
    }
    signingKeys.forEach { (name, value) ->
        if (value != value!!.trim()) {
            return "teambayes.signing.$name has a space or tab at the start or end. A properties file keeps a trailing " +
                "space as part of the value: remove it."
        }
    }
    if (signingStoreFile?.isFile != true) {
        return "teambayes.signing.storeFile does not point at an existing file. Write the full path, and check the drive is " +
            "connected. In a .properties file a backslash must be doubled (C:\\\\keys\\\\upload.jks) or use forward slashes."
    }
    return null
}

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
                storeFile = signingStoreFile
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
    // `check` runs the guard for every variant, so a forbidden permission can't slip past it.
    tasks.named("check") { dependsOn(verify) }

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
        tasks.named("check") { dependsOn(verifyTest) }
    }
}

// Checked as soon as Gradle has worked out which tasks will run, before any of them (so
// before compiling), and only if something is going to package a release. Unsigned release
// *APKs* are allowed when no property is set, for size checks; an unsigned bundle isn't.
gradle.taskGraph.whenReady {
    val paths = allTasks.map { it.path }.toSet()
    val packagesRelease = paths.any { it == ":app:packageRelease" || it == ":app:packageReleaseBundle" || it == ":app:assembleRelease" || it == ":app:bundleRelease" }
    if (packagesRelease) {
        signingProblem()?.let { throw GradleException(it) }
        val wantsBundle = ":app:bundleRelease" in paths || ":app:packageReleaseBundle" in paths
        if (wantsBundle && !hasSigningKey) {
            throw GradleException(
                "Can't build a signed release bundle: the signing properties are not set. Put all four " +
                    "(teambayes.signing.storeFile, storePassword, keyAlias, keyPassword) in ~/.gradle/gradle.properties, " +
                    "outside the repo. docs/release.md explains how to create the key."
            )
        }
    }
}
