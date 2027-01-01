# Walkthrough 6: the release

This is a guided tour of milestone 6: turning the app from something that runs on a
developer's phone into something that can be handed to Google Play. It's written for
someone who knows engineering but is new to Android releases. Skim section 1 for the
shape of it, then dive into whichever part you need. Section 10 says what is left for
the owner.

It describes the code **as it is** at the end of milestone 6. Where the code and the
docs disagree, this follows the code. Every `File.kt:line` link jumps to the line. The
backup page it touches is in [walkthrough 5](05-backup-and-import.md); the permission guard it extends is in
[walkthrough 2](02-match-day.md#the-permission-guard); storage is in [walkthrough 3](03-saving-games.md). The Android ideas each part teaches are
collected, with small snippets, in [learning.md](../learning.md#milestone-6-release). The owner's step-by-step checklist is
[docs/release.md](../release.md): this page explains the code behind it and does not repeat it.

---

## 1. The milestone in one page

**What it does.** Until now the app was only ever built for testing: a **debug build**
that is large, easy to take apart and signed with a throwaway key Android Studio makes
for you. Google Play wants a **release build**: smaller, not debuggable, and **signed**
with a key the owner controls (section 3 explains which key, and what Google Play adds).
This milestone adds that, and the safety rails around it.

Six things changed:

1. **Signing**, with the key's details kept *outside* the repo, and checks that stop a
   half-set-up key from quietly producing the wrong file.
2. **Shrinking** with R8 (the tool that removes unused code and renames the rest), and
   the enum clean-up that shrinking made necessary.
3. **Versions**: one line sets the version name, and the build works out the number
   Google Play needs.
4. **Three permission guards** (debug app, release app, test app), all run by `./gradlew
   check`.
5. **A backup that says when it leaves something out**: a backup file holds only
   finished games, so if a game is unfinished the success line says that game isn't in
   the file.
6. **The owner's paperwork**: a checklist ([docs/release.md](../release.md)), draft store text and a
   draft privacy policy, which this walkthrough only points at.

**The flow.**

```
  version name (one line) ──► version code worked out by AppVersion
                                        │
  key details (4 properties, outside the repo)
        │      none ─────► assembleRelease: unsigned APK (size checks only); bundleRelease refuses
        ├──── some ──────► any release packaging stops, naming what's missing
        └──── all four ──► checked (no stray space, file exists) ──► signed APK / bundle
                                        │
   ./gradlew :app:assembleRelease ──► R8 shrinks and renames ──► guard checks the manifest ──► signed
                                        │
   ./gradlew check ──► permission guards: debug app, release app, debug test APK
```

Six ideas carry the whole thing:

- **The key never touches the repo.** The repo is public. The four signing properties
  are Gradle properties; the release guide tells the owner to keep them only in the
  user-level `~/.gradle/gradle.properties`, and the build refuses to run if they turn up
  inside the project.
- **A release check runs when a release is built, not before.** A half-edited key file
  must never stop you running the tests or opening the project.
- **Shrinking needs no keep rules because the app stores nothing by name.** Stored enum
  text is spelled out in tables, so the shrinker renaming a constant can't change what's
  in the database or a backup file.
- **A version is one string and a number that can't go backwards.** Two different names
  never give the same code, and a later version never gets a lower one.
- **Guards fail loudly.** A forbidden permission, a bad version name or a key in the
  repo stops the build with a sentence saying what to do.
- **The backup is honest about its limits.** If an unfinished game isn't in the file,
  the page says so.

**How we know it's right.** On the laptop, the app has 607 tests (599 before this
milestone) and the engine 91 (87 before), 698 in all, and the release run reported none
failing. The new ones pin the stored enum text, the version rule and the unfinished-game
line. The rest is checked by hand on an emulator, on a shrunk, signed build (section 8).
**The owner's own key and a real Play upload have not been exercised:** nothing here
proves them.

---

## 2. Debug and release builds

**What it's for:** seeing why there are two builds at all, before the details.

An Android app is packaged as an **APK** (the file installed on a phone) or, for Google
Play, an **AAB** (an *app bundle*: Play builds the APK each phone needs from it). Gradle
builds each in a **build type**. The two that matter are `debug` (what you run while
developing) and `release` (what you publish). The differences are set in one block:

- [`build.gradle.kts:155-165`](../../app/build.gradle.kts#L155-L165) The `release` build type turns on **code shrinking** and
  **resource shrinking** ([`build.gradle.kts:159-160`](../../app/build.gradle.kts#L159-L160)), says the app is **not
  debuggable** ([`build.gradle.kts:161`](../../app/build.gradle.kts#L161), so nobody can attach a debugger to the shipped
  app), points at the rules file ([`build.gradle.kts:162`](../../app/build.gradle.kts#L162)), and attaches the signing
  key if there is one ([`build.gradle.kts:163`](../../app/build.gradle.kts#L163)).
- [`build.gradle.kts:167-172`](../../app/build.gradle.kts#L167-L172) `buildConfig = true` makes Android generate a
  `BuildConfig` class with a `DEBUG` flag. It is `true` in debug builds and `false` in
  release ones, and it is how the debug-only "Load sample players" button stays out of
  the published app (see [walkthrough 3](03-saving-games.md#addplayersstepkt)).
- [`build.gradle.kts:32`](../../app/build.gradle.kts#L32) `base.archivesName` names every output after the version, so a
  release is `teambayes-0.1.0-release.apk`.

Android idea here: see [learning.md](../learning.md#a-release-build-is-a-different-build).

---

## 3. Signing, and where the key lives

**What it's for:** making every upload to Play provably come from the owner, without the
key ever being near the public repo.

**What signing is.** Android refuses to install an update unless it is signed by the
same key as the app already on the phone. A key lives in a **keystore** (a `.jks` file)
with an **alias** (the key's name inside it) and passwords. The JDK's `keytool` makes a
PKCS12 keystore that doesn't ask for a separate key password, so the build's two
password properties (`storePassword`, `keyPassword`) normally hold the same password
([docs/release.md](../release.md), step 1).

**Which key, and what Play changes.** A build the owner installs straight onto a phone
(sideloaded) is signed with whatever key built it, so if that key is lost or leaked,
updates over that install stop working, or someone else could sign one. Google Play
works differently ([docs/release.md](../release.md), steps 2 and 8): with **Play App Signing** (the
default, and what the guide tells the owner to keep) Google holds the key that signs
what phones actually install. The owner holds only an **upload key**: the key that
proves an upload to Play Console came from the owner. **Losing** it means a reset
through Play Console, slower than it sounds, which is why the guide has the owner back
it up before first use. **Leaking** it is less dire than leaking a sideload key: on its
own it can't publish anything (an upload also needs the owner's Play Console account),
and it can't update phones that installed from Play, because those check Google's key.
But it can sign an update to any copy installed directly from a build signed with it,
and it would have to be replaced through the same reset. So it is still the most
sensitive file in the project. The same reasoning is why a sideloaded build and a Play
build can't replace each other (section 9).

### Where the details go

- [`build.gradle.kts:35-55`](../../app/build.gradle.kts#L35-L55) The comment at the top of the signing block is the
  contract. The four values are Gradle properties: `teambayes.signing.storeFile`,
  `storePassword`, `keyAlias` and `keyPassword` ([`build.gradle.kts:56-57`](../../app/build.gradle.kts#L56-L57)). The build
  will read a Gradle property from anywhere Gradle looks, command line included (the
  next bullet says why that's unwise). The guide tells the owner to put them only in the
  **user-level** `~/.gradle/gradle.properties`, which is outside every project on the
  computer, so no project file or typed command ever holds them.
- **Never with `-P` on the command line.** `-Pteambayes.signing.storePassword=…` works,
  and it is the wrong way: a typed command is saved in the shell's history file and
  shows in the list of running processes, where other programs and people on the
  computer can read it. The comment says so ([`build.gradle.kts:37-38`](../../app/build.gradle.kts#L37-L38)), and there is
  deliberately no "safe one-off" form.
- [`.gitignore:31-39`](../../.gitignore#L31-L39) `.gitignore` blocks `*.jks`, `*.keystore`, `*.p12`, `*.pfx`,
  `*.pk8`, `*.pem` and `keystore.properties`, as a second net in case someone puts a key
  file in the folder.
- [`build.gradle.kts:59-83`](../../app/build.gradle.kts#L59-L83) The one check that **always** runs. It looks at
  `local.properties` and every module's `gradle.properties` inside the project and stops
  the build if any of them holds a `teambayes.signing.` property. It reads each file the
  way Gradle does ([`build.gradle.kts:65-70`](../../app/build.gradle.kts#L65-L70): a byte-order mark skipped, `\uXXXX`
  escapes decoded, so `\u0074eambayes…` can't hide), and falls back to scanning lines if
  the file can't be loaded ([`build.gradle.kts:71-76`](../../app/build.gradle.kts#L71-L76)). A comment that merely names the
  properties is fine. The message names the file, relative to the repo, and never a
  password ([`build.gradle.kts:78-81`](../../app/build.gradle.kts#L78-L81)).

### What happens with none, some or all four

| Properties set | `assembleRelease` | `bundleRelease` |
|---|---|---|
| **None** | Works, and makes `…-release-unsigned.apk`: fine for checking size, can't be installed. | Stops before compiling: an unsigned bundle is useless to Play. |
| **One to three** (or one left empty) | Stops at once, naming the missing or empty ones. | Same. |
| **All four** | The values are checked (no space or tab at the start or end, and the keystore must be an existing file), then the APK is signed. | Same, then a signed `.aab`. |

Where each row lives in the code:

- [`build.gradle.kts:85-90`](../../app/build.gradle.kts#L85-L90) `hasSigningKey` is true only if all four are present and
  not blank. `signingStoreFile` turns the path into a file, and **expands a leading
  `~/`**, because Java's file handling doesn't ([`build.gradle.kts:88`](../../app/build.gradle.kts#L88)).
- [`build.gradle.kts:93-115`](../../app/build.gradle.kts#L93-L115) `signingProblem()` is the function that says what's wrong,
  or nothing. Nothing set means nothing is wrong ([`build.gradle.kts:94`](../../app/build.gradle.kts#L94)). Missing or
  empty ones are listed ([`build.gradle.kts:95-103`](../../app/build.gradle.kts#L95-L103)). A space or tab at the start or
  end of a value is refused, because in a `.properties` file a trailing space is part of
  the value and would make a password quietly wrong ([`build.gradle.kts:104-109`](../../app/build.gradle.kts#L104-L109)). A
  keystore path that isn't a file is refused ([`build.gradle.kts:110-113`](../../app/build.gradle.kts#L110-L113)). **None of
  these messages ever prints the path**, because it holds the computer's user name and
  error messages end up in shared logs. The comment adds a caveat
  ([`build.gradle.kts:49-51`](../../app/build.gradle.kts#L49-L51)): the Android Gradle Plugin's *own* error for a wrong
  password does print the path, so don't paste that one anywhere. [docs/release.md](../release.md)
  warns about it too.
- [`build.gradle.kts:144-153`](../../app/build.gradle.kts#L144-L153) The `signingConfigs` block creates a release signing
  config *only if* all four are there. [`build.gradle.kts:163`](../../app/build.gradle.kts#L163) attaches it to the
  release build type under the same condition. With no key, `assembleRelease` therefore
  produces an unsigned file instead of failing.

### When the checks run

The signing checks are not done as the build is set up. They are done once Gradle has
worked out *which tasks will run*, and only if one of them packages a release:

- [`build.gradle.kts:325-342`](../../app/build.gradle.kts#L325-L342) `gradle.taskGraph.whenReady` looks at the task list.
  `packagesRelease` is true if `assembleRelease`, `bundleRelease` or the packaging tasks
  behind them are in it ([`build.gradle.kts:330`](../../app/build.gradle.kts#L330)). Only then does it call
  `signingProblem()` ([`build.gradle.kts:332`](../../app/build.gradle.kts#L332)) and, for a bundle with no key, stop with
  a plain message ([`build.gradle.kts:333-340`](../../app/build.gradle.kts#L333-L340)). This happens before anything compiles.
- **Why not simply check at the top of the file?** Because the top of the file runs for
  *every* task, including `./gradlew test`, the debug build and Android Studio's project
  sync. A typo in a key file, or an unplugged drive holding the keystore, would then
  block work that has nothing to do with releasing. The comment says so
  ([`build.gradle.kts:40-41`](../../app/build.gradle.kts#L40-L41)). The one exception is the keys-in-the-repo check above,
  which costs nothing and must never be skipped.

Android idea here: see [learning.md](../learning.md#checking-a-rule-when-it-matters-not-when-gradle-starts) and [learning.md](../learning.md#a-password-on-a-command-line-is-a-password-in-the-history).

---

## 4. Shrinking

**What it's for:** making the published app smaller, without changing what it does.

**R8** is the tool the Android build uses. It follows the code from the app's entry
points, removes what nothing reaches, and **renames** what's left to short names (`a`,
`b`…). Resource shrinking does the same for images, strings and layouts nothing uses.
The release build is about 7.2 MB against about 19 MB for debug (numbers recorded in
[decisions.md](../decisions.md#releases-are-shrunk-with-r8-and-the-app-needs-no-keep-rules-of-its-own)).

The risk is **reflection**: code that looks things up *by name* at run time. If R8
renames or removes the thing, the lookup fails, and only on the shrunk build. A **keep
rule** tells R8 "leave this alone". The surprise here is that the app needs none.

- [`proguard-rules.pro:1-25`](../../app/proguard-rules.pro#L1-L25) `proguard-rules.pro` is the rules file, and it is almost
  all comment, on purpose. It explains why nothing is needed: Room keeps its generated
  database class, the bundled SQLite driver keeps its native methods, and coroutines,
  Compose and kotlinx-serialization ship their own rules, which R8 applies automatically
  ([`proguard-rules.pro:3-13`](../../app/proguard-rules.pro#L3-L13)). The app uses only the JSON *tree* API, with no
  `@Serializable` classes, so nothing is looked up by name.
- [`proguard-rules.pro:27-31`](../../app/proguard-rules.pro#L27-L31) The only two lines that do anything are about crash
  reports. The first (`-keepattributes SourceFile,LineNumberTable`) keeps line numbers
  and the source-file attribute in stack traces; the second (`-renamesourcefileattribute
  SourceFile`) replaces the real file name in that attribute with the text "SourceFile",
  so the shipped app doesn't carry it. The **mapping file** R8 writes turns a shrunk
  stack trace back into readable names; the release guide has the owner keep a copy of
  it for every version, and the bundle carries one for Play Console.
- "Adding rules the build doesn't need would only make the APK bigger"
  ([`proguard-rules.pro:24`](../../app/proguard-rules.pro#L24)).

### Why the enum tables exist

One thing *did* depend on names. Three enums were stored as their own names in lower
case (`name.lowercase()`), so `Selection.GENERATED` was written as `generated`. That is
storage following a Kotlin name: rename the constant, or let R8 rename it, and old rows
and backup files no longer read back. So the stored text is now spelled out:

- [`Mapping.kt:35-37`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Mapping.kt#L35-L37) The comment states the rule: the codes are written to the
  database and to backup files, so they "must never follow the Kotlin names".
- [`Mapping.kt:39-45`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Mapping.kt#L39-L45) `Selection.toCode()` is a `when` with one line per constant
  (`GENERATED` to `"generated"`…), [`Mapping.kt:51-55`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Mapping.kt#L51-L55) does the same for `GameSource`,
  and [`Mapping.kt:61-65`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Mapping.kt#L61-L65) for `Team`. (`Outcome` always had such a table,
  [`Mapping.kt:21-26`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Mapping.kt#L21-L26).) The strings are exactly the ones already stored, so **no
  migration was needed**. The way back, `selectionFromCode()` ([`Mapping.kt:47-49`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Mapping.kt#L47-L49)),
  searches the same table.
- [`CodeStringsTest.kt:17-74`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/CodeStringsTest.kt#L17-L74) `CodeStringsTest` has six tests. Selection
  ([`CodeStringsTest.kt:19`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/CodeStringsTest.kt#L19)) and source ([`CodeStringsTest.kt:33`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/CodeStringsTest.kt#L33)) each pin every
  constant's stored text and check that reading the text back gives the same constant.
  Team ([`CodeStringsTest.kt:42`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/CodeStringsTest.kt#L42)) only pins the text: the function that reads a team
  back is private to `Mapping.kt`, so the test can't call it. Winner
  ([`CodeStringsTest.kt:47`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/CodeStringsTest.kt#L47)) pins the database text and reads it back, and also pins
  the separate backup-file text (`bibs`, `nonBibs`, `draw`). Game status
  ([`CodeStringsTest.kt:60`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/CodeStringsTest.kt#L60)) pins the two status strings `pending` and `final`. Its
  comment says what a failure means: fix the code, not the test, because "a real format
  change needs a migration and a file version".
- The screen choice is the other enum that was *saved*: [`TeamBayesApp.kt:25-38`](../../app/src/main/kotlin/io/github/valnrys/teambayes/TeamBayesApp.kt#L25-L38) saves
  `AppScreen` as text (its name, or an empty string while undecided) with a `Saver`, and
  [`TeamBayesApp.kt:62`](../../app/src/main/kotlin/io/github/valnrys/teambayes/TeamBayesApp.kt#L62) uses it. Saved state only has to survive a rotation or Android
  closing the app, not an upgrade, and the name text keeps the bundle free of an enum
  object R8 could rename. The test is [`CodeStringsTest.kt:66`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/CodeStringsTest.kt#L66).

R8's default rules keep an enum's `values()` and `valueOf()`, so the other saved state
(the tabs, the match-day step) that is saved as names keeps working; that was checked on
a shrunk build ([`proguard-rules.pro:14-23`](../../app/proguard-rules.pro#L14-L23)).

Android idea here: see [learning.md](../learning.md#a-shrinker-can-rename-your-enums).

---

## 5. Version names and codes

**What it's for:** making "this is a newer build" something Android and Google Play can
compare, without the owner doing sums.

Two values describe a build. **`versionName`** is what people read (`0.1.0`).
**`versionCode`** is a whole number the system compares: Play rejects an upload whose
code isn't higher than every earlier one, and a phone refuses to install a lower code
over a higher one.

- [`build.gradle.kts:17-29`](../../app/build.gradle.kts#L17-L29) The version is one line, `appVersionName`
  ([`build.gradle.kts:24`](../../app/build.gradle.kts#L24)). The code is worked out from it by `AppVersion.code`
  ([`build.gradle.kts:25-29`](../../app/build.gradle.kts#L25-L29)); if the name is bad, the error points back at that line.
  [`build.gradle.kts:131-132`](../../app/build.gradle.kts#L131-L132) hands both to Android.
- [`AppVersion.kt:10-37`](../../buildSrc/src/main/kotlin/AppVersion.kt#L10-L37) `AppVersion.code` is the whole rule: `major * 10000 + minor *
  100 + patch`, so `0.1.0` is 100, `0.1.1` is 101 and `0.2.0` is 200.
  - [`AppVersion.kt:14`](../../buildSrc/src/main/kotlin/AppVersion.kt#L14) The name must be **exactly three plain numbers**, with no
    leading zeros, no signs and no extra parts. So two different names can't give the
    same code.
  - [`AppVersion.kt:26-29`](../../buildSrc/src/main/kotlin/AppVersion.kt#L26-L29) Minor and patch must each be 0 to 99, because each gets two
    digits. That is what keeps a later version from getting a lower code.
  - [`AppVersion.kt:30-32`](../../buildSrc/src/main/kotlin/AppVersion.kt#L30-L32) The largest major is 209,999, so the code stays under the
    2,100,000,000 Play accepts.
  - [`AppVersion.kt:34`](../../buildSrc/src/main/kotlin/AppVersion.kt#L34) `0.0.0` would give code 0, which Play rejects, and is refused.
  - Every failure message says what to change ([`AppVersion.kt:19-34`](../../buildSrc/src/main/kotlin/AppVersion.kt#L19-L34)).
- It lives in `buildSrc` ([`build.gradle.kts:1-9`](../../buildSrc/build.gradle.kts#L1-L9)), a special folder of build code
  Gradle compiles before everything else. It uses no Gradle types ([`AppVersion.kt:8`](../../buildSrc/src/main/kotlin/AppVersion.kt#L8))
  so a normal test could run it.

### How it is tested

`buildSrc` has no tests of its own, and the engine module does. So the engine's tests
test a *copy*:

- [`build.gradle.kts:33-43`](../../engine/build.gradle.kts#L33-L43) A `Sync` task, `copyAppVersionForTest`, copies just
  `AppVersion.kt` into the engine's build folder, and only that copy is a test source
  root. The build file's comment says the copy exists so the test reaches that very file
  "without making one folder a source root of two modules"; [decisions.md](../decisions.md#version-names-are-strict-and-the-check-is-tested) adds why:
  IDEs drop such a folder from one of the modules.
- [`AppVersionTest.kt:15-57`](../../engine/src/test/kotlin/buildlogic/AppVersionTest.kt#L15-L57) `AppVersionTest` (4 tests) checks known names
  ([`AppVersionTest.kt:17`](../../engine/src/test/kotlin/buildlogic/AppVersionTest.kt#L17)), that a later version always gets a higher code over a grid
  of versions ([`AppVersionTest.kt:28`](../../engine/src/test/kotlin/buildlogic/AppVersionTest.kt#L28)), that malformed names are refused with the rule
  in the message ([`AppVersionTest.kt:40`](../../engine/src/test/kotlin/buildlogic/AppVersionTest.kt#L40)) and that the limits hold
  ([`AppVersionTest.kt:49`](../../engine/src/test/kotlin/buildlogic/AppVersionTest.kt#L49)). Its comment says to edit the `buildSrc` file, never the
  generated copy.

Android idea here: see [learning.md](../learning.md#count-what-actually-ran).

---

## 6. The three permission guards

**What it's for:** making it impossible to ship, or even to pass `check`, with a
permission nobody has audited. The guard itself is described in [walkthrough 2](02-match-day.md#the-permission-guard); this
milestone widened where it runs.

An app's **permissions** are listed in its manifest, and libraries add their own when
the manifests are merged, so an accidental `INTERNET` could arrive without anyone
editing our files. `VerifyPermissions` reads the merged result and fails the build if
anything isn't on an allowlist.

- [`build.gradle.kts:294-306`](../../app/build.gradle.kts#L294-L306) For each app variant (debug and release), the
  `onVariants` block registers a guard task, `verifyAllowedPermissionsDebug` and
  `verifyAllowedPermissionsRelease`, as a *transform* of the merged manifest, so nothing
  that packages the app can skip it. Its allowlist is one entry, the app's own
  `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` ([`build.gradle.kts:299`](../../app/build.gradle.kts#L299)), which AndroidX
  adds for the app's private broadcasts and which grants nothing to anyone else.
- [`build.gradle.kts:308-322`](../../app/build.gradle.kts#L308-L322) **New:** the instrumented-test APK has its own manifest
  and its own guard, `verifyAllowedPermissionsDebugAndroidTest`. Its allowlist is
  exactly one entry, `android.permission.REORDER_TASKS` ([`build.gradle.kts:315`](../../app/build.gradle.kts#L315)),
  which the Espresso test library adds so tests can bring their screen to the front. The
  test APK is never shipped, but the guard keeps the rule the same everywhere: an
  `INTERNET` in it fails too.
- [`build.gradle.kts:306`](../../app/build.gradle.kts#L306) and [`build.gradle.kts:321`](../../app/build.gradle.kts#L321) **`check` depends on all
  three.** Before, the guards only ran when something packaged that variant, so
  `./gradlew check` could pass with a forbidden permission in the test APK. Now it
  can't.

The release APK ends up requesting only its own
`DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`, and the test APK only `REORDER_TASKS` (read
from the built APKs by the release run; the test APK's one-entry allowlist and why is
recorded in [decisions.md](../decisions.md#the-permission-guard-also-checks-the-androidtest-apk)).

---

## 7. A backup that says what it left out

**What it's for:** not letting someone uninstall the app believing everything is saved
when a game is still unfinished.

A backup file holds only **finished** games ([walkthrough 5](05-backup-and-import.md#3-the-backup-file)). Before, the page just
said "Saved 12 players and 34 games." with no hint that an unfinished game on Match day
wasn't in it. That matters most before uninstalling the app (for instance to switch from
a self-installed build to a Play build, see [docs/release.md](../release.md)), where the unfinished
game would otherwise be lost silently.

- [`strings_backup.xml:19`](../../app/src/main/res/values/strings_backup.xml#L19) The Back up section's text now says **"Saves every player
  and finished game to one file. You choose where: this phone, a memory card, or a drive
  app."** The word *finished* is the new part.
- [`BackupViewModel.kt:64-69`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L64-L69) The success outcome, `Saved`, gained a flag,
  `unfinishedLeftOut`, true when a game was unfinished at that moment.
- [`BackupViewModel.kt:461-465`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L461-L465) After the file is written, the back-up path reads
  whether a game is unfinished (`pendingGameNow()`) and puts the answer in the outcome.
  It takes no copy lock and touches no other page state, so backing up stays as
  independent as before.
- [`BackupWords.kt:110-113`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupWords.kt#L110-L113) The sentence picks a string by that flag:
  [`strings_backup.xml:47`](../../app/src/main/res/values/strings_backup.xml#L47) **"Saved 12 players and 34 games."**, or
  [`strings_backup.xml:49`](../../app/src/main/res/values/strings_backup.xml#L49) **"Saved 12 players and 34 games. The unfinished match day
  isn't in the file: finish it and back up again to include that game."** (The numbers
  fill in from plurals, so it reads "1 player" and "1 game" correctly.) Neither is a
  problem message: the flag doesn't turn the success into an error
  ([`BackupWordsTest.kt:135`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupWordsTest.kt#L135)).

**An honest limit.** [`BackupViewModel.kt:898-909`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L898-L909) The answer is read when the file has
been written, not when its contents were gathered, which was before the file picker
opened, perhaps minutes earlier. A game finished or started in between can make the line
wrong in either direction. The code's comment says why that was accepted: making them
agree would mean carrying the flag inside the snapshot that every reader of it then has
to handle, for a line that only nudges. A failed read counts as "no unfinished game"
([`BackupViewModel.kt:910-916`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L910-L916)), so in that case the line is simply the plain one.

**Tests.** [`BackupViewModelTest.kt:229`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L229) With a game seeded as unfinished, the outcome
carries the flag; [`BackupViewModelTest.kt:238`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L238) with none, it doesn't.
[`BackupWordsTest.kt:131-135`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupWordsTest.kt#L131-L135) The words test checks the new string and that it isn't a
problem. [`BackupScreenTest.kt:143`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/BackupScreenTest.kt#L143) A screen test shows the full sentence on the page.

---

## 8. Testing, and what was checked by hand

**What it's for:** saying plainly what has been proved, and what hasn't.

### On the laptop

The last full count, from the `@Test` annotations in the files, is **607 app tests** and
**91 engine tests** (698 together, the same as the release run reported), **131 on a
phone or emulator** (one new this milestone: a screen test for the unfinished-game line)
and **96 Python tests** for the web-history converter (unchanged). The engine module's
four new tests are the version rule, which is why the engine count grew even though no
engine code did.

New tests this milestone: [`CodeStringsTest.kt:17-74`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/CodeStringsTest.kt#L17-L74) `CodeStringsTest` (6 tests,
above), [`AppVersionTest.kt:15-57`](../../engine/src/test/kotlin/buildlogic/AppVersionTest.kt#L15-L57) `AppVersionTest` (4), [`BackupViewModelTest.kt:229`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L229)
and [`BackupViewModelTest.kt:238`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L238) in `BackupViewModelTest` (2), one more assertion
block in `BackupWordsTest` ([`BackupWordsTest.kt:131-135`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupWordsTest.kt#L131-L135)), and
[`BackupScreenTest.kt:143`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/BackupScreenTest.kt#L143) one screen test.

Two checks aren't tests in the usual sense. **`check` now runs all three permission
guards**, so a forbidden permission fails it. And the build's own refusals (a half-set
key, a bad version name, a key inside the repo) are checked by running the build and
reading the message, as the decisions entries record.

### By hand, on an emulator

Everything below was done **on an emulator, never on a real phone**, with a throwaway
signing key, on the shrunk, signed build:

- an **upgrade** from a release build of the milestone 4 code (database version 1,
  signed with the same throwaway key), with this build installed over it, with a
  finished game and an unfinished one: the data, and the unfinished game, survived the
  database migration;
- five cold starts showing the unfinished-game card;
- backup with and without an unfinished game, and restoring the invented web file,
  including rotating the phone while the restore question was showing;
- leaving the page and force-stopping the app after a "yes" to a restore; undo; keep; a
  truncated file and a contradictory file, both refused;
- a force-stop during an undo on a 2,000-game history;
- first run; a full match day; History edit and delete; Players rename and deactivate;
  font scale 1.5.

The **release-build smoke test** in [docs/release.md](../release.md) covers the core of this routine
(upgrade, clean install, first run, a match day, close and reopen, the tabs, backup and
restore, rotation, no sample-players button, the permissions list, the log), written as
steps for the owner. The extra edge cases above (force-stops, the big history, font
scale) are not in it.

### What has *not* been exercised

- **The owner's own key, and a real Google Play upload.** Only a throwaway key was used.
- **A real phone.** Everything above ran on an emulator.
- **The 0.1.0 to 0.1.1 upgrade and the downgrade refusal** (Android refused to put 100
  over 101) were checked on an earlier version of this branch and not re-run at the end.

The last full run was on the rebased branch, before its last few commits. On the laptop:
607 app and 91 engine tests, none failing; lint clean in the debug and release builds;
all three permission guards passing; and the 96 Python tests. On an emulator only: the
instrumented suite ran 131, with none failing and 1 skipped (the timing test, which
skips itself on an emulator by design). The commits after that run changed only
comments, the release guide and these docs, not behaviour. The instrumented suite is the
same kind of test as in [walkthrough 5](05-backup-and-import.md#on-a-phone-or-emulator); its only new test this milestone is the screen
test in section 7.

### The emulator, not your phone

Unchanged from [walkthrough 3](03-saving-games.md#the-emulator-not-your-phone), and it matters more now that a release can be installed:
**run instrumented tests and release smoke tests on an emulator or a spare phone, never
on the phone that holds the group's games.**

---

## 9. For the owner: what happens to your own phone

Android won't install one signature's app over another's. The copy on the owner's phone
(installed with Gradle) and the one Google Play delivers are signed differently, so
switching between them means **uninstalling first, and uninstalling deletes every player
and game on that phone.** So: finish or discard any unfinished game, back up to a file,
copy the file off the phone, check it on a spare device, *then* uninstall.
[docs/release.md](../release.md) has this as a warning box at the top, and the README repeats it.

---

## 10. What is left

**For the owner**, all in [docs/release.md](../release.md) (this page does not repeat it): make the
upload key and back it up; set the four properties; pick the version; build and check;
smoke-test the signed APK on a spare device (the upgrade test comes first, then a clean
install and a walk through the app); check `git status` is clean and note the commit,
then build the bundle, so that commit can be tagged once Play accepts it (a fix made
during the smoke test means repeating the build and smoke test first); set up the app in
Play Console, fill in the listing and forms (drafts are in
[`docs/store-listing-draft.md`](../store-listing-draft.md) and [`docs/privacy-policy-draft.md`](../privacy-policy-draft.md)), and run the
closed test Play asks of a new personal account.

**For the code**, the gaps are in the next section.

---

## 11. Known gaps

- **The unfinished-game line can be wrong by a few minutes.** The answer is read after
  the write, not when the file's contents were gathered (section 7).
- **Nothing has run with the owner's real key.** A typo in a real path or password shows
  only when the owner first builds.
- **The upgrade and downgrade tests are by hand.** Nothing in the test suite installs an
  older build first; the owner's checklist does it on a spare device before each
  release.
- **No keep rules are tested against a future library.** New libraries ship their own
  rules, but a new one that looks things up by name should be smoke-tested on the shrunk
  build.
- **The bottom bar stays visible in landscape, and a player's Skill can be negative.**
  Both are described in [walkthrough 4](04-players-history-rankings.md#9-known-gaps).

---

## 12. Questions you might ask

**Why not put the key in the repo, encrypted?** The repo is public, and a key that ever
touched it must be treated as leaked. The build refuses to run if the four properties
are found in the project's own property files, and `.gitignore` blocks the usual key
file types as a backstop.

**Why shouldn't the passwords be passed on the command line?** The build would accept
them there, but what you type is saved in the shell's history and is visible in the
process list while the build runs. A property in the user-level file is neither.

**Why does a typo in the key stop only release builds?** So the tests and the debug app
never depend on the signing setup. The checks wait until Gradle knows a release is about
to be packaged.

**Why doesn't `assembleRelease` fail with no key?** An unsigned APK is useful for
checking size. It can't be installed, and it is named `…-release-unsigned.apk` so it
can't be mistaken for one that can. An unsigned *bundle* is useless to Play, so
`bundleRelease` stops.

**Why are there no keep rules?** The libraries bring theirs, and the app looks nothing
up by name. Rules the build doesn't need only make the app bigger.

**Why spell out `"generated"` when `name.lowercase()` gave the same text?** Because that
only worked while nobody renamed a constant, and R8 may rename them. A written table
can't change by accident, and a test pins every string.

**Why does the version have to be three plain numbers?** So two names never give the
same code and a later version never gets a lower one. Play rejects an upload whose code
isn't higher than every earlier one.

**Why is `AppVersion` copied into the engine to be tested?** So the very file the build
uses is the one tested, without one folder being a source root of two modules.

**Can I update my own phone to the Play version?** Not directly: the signatures differ.
Back up, uninstall, install from Play, restore (section 9).
