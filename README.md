# TeamBayes

An offline Android app that picks balanced 5-a-side teams and learns from results.

**Status:** the rating engine (Kotlin, checked against openskill reference fixtures) is done, and the Android app stores its players and games on the phone. First run asks for the players and a rough ranking. After that a bottom bar has four tabs. **Match day** picks one of three proposed Bibs / Non-bibs splits or makes teams by hand, saves the game, records goals as they go in, and shows how the result moved everyone's Skill; an unfinished game survives the app being closed. **Rankings** lists everyone by Skill with their record and recent form. **Players** renames, deactivates, deletes (only someone who has never played) and adds players, with a Skill chart per player. **History** lists every finished game and lets you correct or delete one; ratings follow. **Players → Back up & restore** saves every player and finished game to a file you choose (it says so if an unfinished game isn't in it) (no permission needed) and puts them back from one, with a copy of what was replaced so a restore can be undone; first run has a "Restore from a backup" link too. A small laptop tool, [`tools/webimport`](tools/webimport/README.md), turns a dump of the original web version's history into such a file. What is left is publishing: see [docs/release.md](docs/release.md). See [docs/model.md](docs/model.md) for how it works, and the walkthroughs of the [engine](docs/walkthrough/01-engine.md), [match day](docs/walkthrough/02-match-day.md), [saving games](docs/walkthrough/03-saving-games.md), [players, history and rankings](docs/walkthrough/04-players-history-rankings.md), [backup and import](docs/walkthrough/05-backup-and-import.md), and [the release](docs/walkthrough/06-release.md) for a tour of the code.

## Licence

Apache License 2.0. See [LICENSE](LICENSE).

## Modules

- `:engine`: the pure Kotlin rating and team-balancing engine. No Android, no runtime dependencies.
- `:app`: the Android app (Jetpack Compose, Material 3). It depends on `:engine`.

## Build and install the app

You need the Android SDK with platform 37 (`compileSdk 37`), either through Android Studio or the command-line tools, and JDK 21. Point `local.properties` at the SDK (`sdk.dir=/path/to/sdk`), or set `ANDROID_HOME`.

```sh
./gradlew :app:assembleDebug   # builds the APK
ANDROID_SERIAL=<serial> ./gradlew :app:installDebug    # installs it on that one device (see `adb devices`)
```

**Careful with your real phone.** A build you install this way is signed differently from the one Google Play will deliver, and Android won't install one over the other: you have to uninstall first, which **deletes every player and game on that phone**. Before switching between a self-installed build and a Play build, first finish or discard any unfinished game on Match day (a backup file holds only finished games), then use Players → Back up & restore → Back up to a file, copy the file off the phone, and restore it afterwards. [docs/release.md](docs/release.md) has the details.

TeamBayes is offline by design. Every app build (debug and release) checks the final merged manifest with `verifyAllowedPermissions` and fails if the app asks for any permission that isn't on a short allowlist. INTERNET is not on it. The instrumented-test APK's manifest is checked too, against its own allowlist (just `REORDER_TASKS`, which the Espresso test library asks for).

## Build a release

```sh
./gradlew :app:assembleRelease   # shrunk APK; unsigned unless a signing key is set up
./gradlew :app:bundleRelease     # the signed .aab that Google Play takes; needs the key
```

Release builds are shrunk with R8 and named with the version, e.g. `teambayes-0.1.0-release.apk`. The signing key is never in the repo: it comes from Gradle properties in `~/.gradle/gradle.properties`. Without it `assembleRelease` makes an unsigned APK and `bundleRelease` stops with a message saying what's missing. [docs/release.md](docs/release.md) is the step-by-step guide, including how to create the key and what Play Console asks for.

## Run the tests

```sh
./gradlew test                          # engine and app unit tests
python3 -I -m unittest discover -s tools/webimport   # the web-history converter's tests
ANDROID_SERIAL=<emulator serial> ./gradlew :app:connectedDebugAndroidTest # needs an emulator or a spare phone; includes an on-device timing check
```

Run the instrumented tests on an emulator or a spare phone, never on the phone that holds your group's games. They use an in-memory database and leave the app installed, but installing a debug build over your real app could still cost data.
