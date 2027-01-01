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
# The app itself uses no reflection and no serialization library. Its enums are stored as
# text and read back with valueOf, which R8's default Android rules already protect.
# Adding rules the build doesn't need would only make the APK bigger.

# Keep file names and line numbers in crash stack traces. Play Console uses the mapping
# file inside the bundle to turn the renamed classes back into readable ones, and
# renaming the source file hides the real file names from anyone reading the APK.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
