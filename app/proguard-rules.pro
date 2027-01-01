# R8 keep rules for the release build.
#
# Almost nothing is needed here, on purpose. The libraries TeamBayes uses ship their own
# "consumer" rules, which R8 applies automatically (checked in the build's
# outputs/mapping/release/configuration.txt):
#   - Room 3 keeps the generated database class (TeamBayesDatabase_Impl) and its no-argument
#     constructor, which Room creates by name.
#   - The bundled SQLite driver keeps its JNI `native` methods, which the native library
#     libsqliteJni.so looks up by name.
#   - Kotlin coroutines and Compose (androidx) bring their own rules too.
#   - kotlinx-serialization ships its own rules too. The app uses only its JSON tree API
#     (JsonElement, buildJsonObject, Json.parseToJsonElement) for backup files: no
#     @Serializable classes, no compiler plugin, nothing looked up by name.
# The app's own code uses no reflection. Its enums (Step, Selection, Outcome, the tabs...) are
# stored as text and read back with valueOf; R8 keeps an enum's constant names and
# valueOf, and this was checked on a shrunk build (resuming a saved match day, History edit).
# Adding rules the build doesn't need would only make the APK bigger.
# The release build was run on an emulator end to end with no rule added; see docs/decisions.md.

# Keep file names and line numbers in crash stack traces. Play Console uses the mapping
# file inside the bundle to turn the renamed classes back into readable ones, and
# renaming the source file hides the real file names from anyone reading the APK.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
