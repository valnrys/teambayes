# Releasing TeamBayes to Google Play

A checklist the owner can follow alone. Tick each box as you go. Only you can do the
boxes marked **(you)**: making the key and everything in Play Console. The rest is
commands.

Google changes its rules now and then. Where this file describes Play Console, trust the
screen over this page.

> ## ⚠️ READ THIS FIRST: your own phone can't simply be updated to the Play version
>
> **The copy of TeamBayes on your phone (the one you installed yourself, with your group's
> real games in it) has a different signature from the copy Google Play delivers.** Android
> refuses to install one over the other. You must **uninstall first, and uninstalling
> deletes every player and every game on the phone.**
>
> **Before you ever install from Play on the phone that holds your real games:**
> 1. On **Match day, finish or discard any unfinished game first: a backup file holds only
>    finished games.** (The app says so when you back up with a game unfinished.)
> 2. Open **Players → Back up & restore → Back up to a file.**
> 3. **Copy the file off the phone** (to your computer or a drive), then check it is real:
>    restore it on a spare phone or an emulator and look at the players and History. Get
>    the app onto that spare device like this (always `adb -s <that device's serial>`,
>    never a Gradle install task, and never with the phone that holds your real games
>    connected or selected; the uninstall below is on the **spare device only**, and your real
>    phone is untouched until item 4 below):
>    - if the spare device **already has a TeamBayes build** (for example the Play test build
>      from section 10), restore the backup into that one, after clearing its data first
>      (Settings → Apps → TeamBayes → Storage → Clear data);
>    - otherwise run `adb -s <spare serial> uninstall io.github.valnrys.teambayes` (a "Failure"
>      message means there was nothing to remove), then
>      `adb -s <spare serial> install <the signed APK you built in section 5>`.
>
>    **That leaves your real players' names on the spare device: clear the app's data on it
>    afterwards** (Settings → Apps → TeamBayes → Storage → Clear data), and always before
>    taking store screenshots, which must use invented names. No spare device? A weaker
>    check: open the file as text, see that it isn't empty, starts with `{` and ends with
>    `}`. Only a real restore proves the file is good. (The app does check the backup's contents
>    in memory before it writes them, but it does not read the written file back.)
> 4. Only then uninstall TeamBayes from the real phone.
> 5. Install from Play, open it, choose **Restore from a backup** and pick the file.
>
> The same applies every time you switch between a self-installed build and a Play build,
> in either direction. Updates *within* Play are fine and keep your data.

## Before you start

- [ ] A computer with this repo, JDK 21 and the Android SDK set up (see the README).
- [ ] A Google account you are happy to keep for this app for years.
- [ ] A spare phone or an emulator, **not** the phone holding your real games.
- [ ] **Decide what kind of Play developer account you will use, now** (the sign-up below is
      where you choose). A new *personal*
      account must run a closed test with a number of testers for a number of days before it
      can publish to everyone (see step 10, "Testing tracks and the closed-test rule": it was 12 testers for 14
      days when this was written). That takes weeks to arrange, so decide early whether to
      recruit testers or use an organisation account. An organisation account needs a
      D-U-N-S number, which has its own wait (check Play Console for what it asks). Confirm the
      current rules in Play Console.
- [ ] **Then start the Play Console sign-up straight away, even before making the key.**
      Identity checks can take days. (Step 8 says what to do once you're in.)

## 1. Make your upload key, once **(you)**

This key signs everything you upload to Play and every release APK you install yourself,
and Play will only accept later uploads signed with it (or a replacement you have registered
with Play, which is a hassle), so keep it safe and backed up. Run this **outside the repo**, for
example in your home folder:

```sh
keytool -genkeypair -v -keystore ~/teambayes-upload.jks -alias teambayes-upload \
  -keyalg RSA -keysize 2048 -validity 10000
```

- `-keystore`: the file that holds the key. Never put it in the repo.
- `-alias`: the key's name inside that file. You need it again in step 3.
- `-validity 10000`: days until it expires (about 27 years). Google needs it to last past
  2033, so don't shorten it.

What `keytool` asks (checked on JDK 21): **Enter keystore password**, **Re-enter new
password**, then six certificate questions (name, unit, organisation, city, state, country;
nobody checks them, press Enter to skip or use "TeamBayes"), then **Is CN=... correct?**
Type `yes`. **It does not ask for a separate key password.** Current JDKs make a PKCS12
keystore, where the key uses the keystore password. So in step 3 `keyPassword` is the same
as `storePassword`, unless your `keytool` really did ask for a second one.

Then lock the file down so other accounts on the computer can't read it:

```sh
chmod 600 ~/teambayes-upload.jks
```

- [ ] Key file made, outside the repo, with `chmod 600`.

## 2. Back up the key now, before you use it **(you)**

- [ ] Copy `teambayes-upload.jks` **and its password** to at least two places you trust (for
      instance a password manager that takes attachments, plus an encrypted USB stick).
      Never the repo, a public folder or plain email. **Keep a working copy on this computer
      too**: the stick is the backup, not the only copy (see step 3).

If the key is lost, Play Console has an upload-key reset, but it is slower than it sounds:
it only exists once Play App Signing is on (step 8), needs a **new** key and an exported
certificate from it, and takes a couple of days. *Check the exact steps in Play Console
under App integrity.* Avoiding that is why you back the key up now.

## 3. Tell the build where the key is **(you)**

Create or open `~/.gradle/gradle.properties` (in your home folder, not the repo). Add:

```properties
teambayes.signing.storeFile=/full/path/to/teambayes-upload.jks
teambayes.signing.storePassword=the keystore password
teambayes.signing.keyAlias=teambayes-upload
teambayes.signing.keyPassword=the same password (see step 1)
```

Then `chmod 600 ~/.gradle/gradle.properties`. **Any Gradle build you run on this computer
can read this file**, so only build projects you trust here.

**Once all four are set, every release build on this machine needs the keystore file to be
present at that path**, and stops if it isn't (so does a release build with some of the four
missing). Debug work (tests, the debug app, opening the project in Android Studio) is never
blocked by this. Keep a working copy of the key on the computer you build on; don't leave
it only on a USB stick or cloud drive you have unplugged. To make an unsigned release
APK for a size check, remove or comment out the four lines.

Things that trip people up in a `.properties` file:

- Write the **full path**. `~` is not expanded by Java (the TeamBayes build expands a leading
  `~/` for you, but write it in full anyway so it matches what you see in a terminal).
- A backslash is an escape character: on Windows write `C:\\keys\\upload.jks` (doubled) or
  use forward slashes.
- A **space at the end of a line is part of the value**, and the build refuses one. Don't
  leave any after the password.

**Never put the passwords on the command line** (no `-Pteambayes.signing.storePassword=...`):
they would stay in your shell history and show in the process list. Never put these lines
in a file inside the repo: every build refuses if it finds a `teambayes.signing.` property in
the root or any module's `gradle.properties`, or in `local.properties` (it reads them the way
Gradle does, so a byte-order mark or a `\u0074` escape doesn't hide one; a comment that merely
names them is fine). (`.gitignore` also blocks `*.jks`,
`*.keystore`, `*.p12`, `*.pfx`, `*.pk8`, `*.pem` and `keystore.properties`.) There is no safe
one-off form: use the user-level file.

If you set some of the four properties but not all (or leave one empty), a release build stops at
once and names the missing or empty ones. (If the password is *wrong*, the Android Gradle Plugin's
own error prints the full keystore path, which holds your user name: don't paste that error
anywhere public.) With none set you get an unsigned release APK, which is fine for checking,
and `bundleRelease` stops because an unsigned bundle is no use to Play.

- [ ] Four properties set in the user-level file, file mode 600.

## 4. Pick the version

The version is one line near the top of `app/build.gradle.kts`: `appVersionName`, as
`major.minor.patch` (for example `0.1.0`): three plain numbers, no leading zeros. The build
works out `versionCode` itself: `major * 10000 + minor * 100 + patch`, so 0.1.0 is 100,
0.1.1 is 101 and 0.2.0 is 200. Minor and patch must each be 0 to 99, and `0.0.0` is
refused (Play rejects code 0). The build says what's wrong if the name doesn't fit.

Play rejects an upload whose `versionCode` isn't higher than every earlier upload, and a
phone refuses to install a lower one over a higher one. **So for every upload, raise
`appVersionName`, even for a fix.** You commit it in step 5, before building.

- [ ] `appVersionName` raised since the last upload (skip for the very first upload).

## 5. Build and check

**Commit the version bump first** and build from a clean tree (`git status` shows nothing
uncommitted), so what you test is what you commit. You'll note the commit hash later, in
step 7, just before building the bundle. (The privacy-policy page in step 9 is a document,
not part of the app, so it can be committed at any time without changing what is built or
which commit you tag.)

```sh
./gradlew test :app:check :app:lintRelease
./gradlew :app:assembleRelease
```

`check` runs the permission guard for the debug build, the release build **and** the test
APK. The guard fails the build if the app asks for any permission beyond the one AndroidX
adds for itself (`DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`, named after the app and giving
nothing to anyone else). The test APK, which is never shipped, may ask only for
`REORDER_TASKS`.

The signed APK is `app/build/outputs/apk/release/teambayes-<version>-release.apk`. (Without
the key you get `...-release-unsigned.apk`, which can't be installed.)

- [ ] Tests, `check` and lint pass.
- [ ] Signed release APK built.

## 6. Smoke-test the signed APK, before building the bundle

R8 shrinks and renames code, which can break things that tests on the debug build never
see, and tests can't fully replace a run on a real build.

1. Use a spare phone or an emulator. **Never have the phone with your real games connected
   while you do this.** Run `adb devices`, note the spare device's serial, and put
   `adb -s <serial>` on **every** adb command (or set `ANDROID_SERIAL=<serial>` for any Gradle
   install or connected-test task). A bare `adb install` goes to whatever is connected.
2. **Upgrade test (for an update; skip this on the very first upload, there is no older
   version).** Uninstall TeamBayes from the spare device if it is installed
   (`adb -s <serial> uninstall io.github.valnrys.teambayes`; a "Failure" message when it
   wasn't there is fine), install the previous release's
   **locally signed APK** (you kept it: see the keep-list in step 7) with `adb -s <serial> install <old apk>`,
   make some data (players, a finished game, an unfinished game with a goal), then install the
   new APK over it with `adb -s <serial> install -r <new apk>`. Check the data is still there.
   This must use two local APKs on a spare device: a copy installed from Play is signed by
   Google's key, so a locally signed APK won't install over it.
3. **Start clean.** Uninstall TeamBayes from the spare device if it is installed
   (`adb -s <serial> uninstall io.github.valnrys.teambayes`; a "Failure" message when it
   wasn't there is fine), then install the new APK fresh:
   `adb -s <serial> install app/build/outputs/apk/release/teambayes-<version>-release.apk`.
   (A copy signed with a different key, such as a debug build, would otherwise refuse to be
   replaced.)
4. Walk through: first run (add players, rank them); a full match day (tick, generate, pick,
   confirm, record goals, finish, read the Skill changes); close the app from the recents
   screen mid-game and reopen (the unfinished game comes back); Rankings; Players (rename,
   deactivate, open a player's page and its chart); History (edit a score, delete a game);
   Back up & restore (save a file, restore it, undo); rotate the phone on match day.
5. Confirm there is no "Load sample players" button (debug builds only) and that the
   permissions list is only the app's own one:
   `$ANDROID_HOME/build-tools/<version>/aapt2 dump permissions <apk>`.
6. Watch `adb -s <serial> logcat` for crashes and `ClassNotFoundException`,
   `NoSuchMethodError` or serialization errors.

`docs/decisions.md` (the R8 entries) records what this found for the versions so far.

- [ ] Smoke test done on the signed release APK.

## 7. Build the bundle and keep what you'll need later

**If the smoke test in section 6 made you fix something,** commit the fix and repeat sections
5 and 6 on the new build first (never ship an APK you haven't smoke-tested).

**Before building the bundle,** check `git status` shows nothing uncommitted, and write down
the commit with `git rev-parse HEAD`. That hash, the one the bundle is built from, is what
you'll tag once Play accepts it.

```sh
./gradlew :app:bundleRelease
```

The bundle is `app/build/outputs/bundle/release/teambayes-<version>-release.aab`. Before
any compiling it stops with a plain message if the key isn't set up.

**Keep, for every release you ship** (and **tag the release only after Play has accepted
the bundle**, using the hash you noted before building it, above: see "After Play accepts it" below):

- [ ] the signed APK, **copied out of `app/build/`** to somewhere safe under the version's
      name (a `clean` wipes that folder), for the next upgrade test;
- [ ] `app/build/outputs/mapping/release/mapping.txt`, **copied somewhere safe under the
      version's name**: the next build overwrites it, and it is the only way to turn a
      shrunk stack trace back into readable names. (The bundle also carries one for Play
      Console; keep your own anyway.)

## 8. Set up the app in Play Console **(you)**

1. Sign up at play.google.com/console as a developer (a one-off fee, identity verification).
   Personal vs organisation: see the note under "Before you start" (not the box at the top). If you started the sign-up early, you
   may already be in.
2. Create the app: name **TeamBayes**, default language, **App** (not game), **Free**.
3. **Play App Signing**: keep the default. Google holds the real signing key; yours is
   only the *upload* key.
4. Fill in the listing and forms in step 9, then upload the `.aab` to **Internal testing**
   (step 10).

## 9. The listing and forms: what Play needs that the repo can't supply **(you)**

Drafts of the words are in [docs/store-listing-draft.md](store-listing-draft.md) and
[docs/privacy-policy-draft.md](privacy-policy-draft.md). Edit them before use.

- [ ] **App icon**, 512 × 512 PNG, and a **feature graphic**, 1024 × 500. (The repo has
      only the launcher icon inside the app.)
- [ ] **Phone screenshots**, at least two (Play's limits change: check the form). Take them
      from the release build with invented names, never real players.
- [ ] **Short description** (80 characters at most) and **full description**: drafts ready.
- [ ] **Privacy policy**: Play wants a public web address.
      1. Copy `docs/privacy-policy-draft.md` to `docs/privacy-policy.md` and edit the copy:
         remove the DRAFT heading and the "Draft" note at the top, fill in the date, and
         put in a contact address. **Anything you commit to this public repo stays in its
         history for good,** so use an address you're happy to publish, or host the policy
         on a page outside the repo instead.
      2. Publish that final file (GitHub Pages, or the file viewed on GitHub) and paste its
         address into Play Console. **Link the final file, not the draft.**
- [ ] **Data safety form.** For this app:
      - Does the app collect or share any of the required user data types? **No.**
      - Play Console only asks the follow-ups (is data encrypted in transit? can users
        ask for deletion?) if you answer **Yes** to collection. With "No" they don't appear.
        If they do appear, re-check the first answer rather than guessing.
- [ ] **Content rating** questionnaire: no violence, no user-to-user sharing, no purchases,
      no location. It should come out suitable for everyone.
- [ ] **Target audience**: Play Console shows age-group tick-boxes, not a "general" option.
      Tick **18 and over**, and none of the under-13 groups (those bring extra Families
      policy rules).
- [ ] **Ads**: none. **App access**: no login needed. **News, government, financial,
      health**: all "no".
- [ ] **Contact email** (shown publicly on the listing).
- [ ] **Target API level.** The app targets Android 17 (API 37). Confirm in Play Console that
      this level is accepted for production uploads.

## 10. Testing tracks and the closed-test rule **(you)**

> **Before the first internal test on your own phone, back up and restore as described in
> the box at the top.** Installing from Play over your self-installed copy is impossible
> without uninstalling, which deletes your games.

- **Internal testing**: up to 100 testers you list by email, live within minutes, no
  review. Best first stop. Try it on a spare phone first. A tester joins through the
  opt-in link from Internal testing → Testers in Play Console, opened on that phone while
  signed in with the listed account; the app won't show up in Play Store search. *Check in
  the Console.*
- **Closed testing**: a wider invited group.
- **Production**: everyone, after Google's review.

**New personal developer accounts have an extra hurdle.** When this was written, Google's
help page ("Testing requirements for new personal developer accounts", at
support.google.com/googleplay/android-developer/answer/14151465) said accounts created
after 13 November 2023 must run a **closed test with at least 12 testers opted in
continuously for 14 days** before they can apply for production access. **Confirm the
current numbers in Play Console before you plan around them**: the rule has changed before
and may apply differently to you (for instance, organisation accounts are treated
differently). Recruit testers early; the days can't be shortened.

- [ ] Internal test passed on a spare phone. **Before installing from Play on the spare phone,
      uninstall the smoke-test APK from it**: it is signed with your upload key, Play's copy
      with Google's, so Android refuses to put one over the other.
- [ ] Your real phone's games backed up, copied off and checked (box at the top).
- [ ] Closed test run for the period Play Console currently asks for.
- [ ] Applied for production.

**After Play accepts it:**

- [ ] Tag the commit the bundle was built from (the hash you noted in step 7), not whatever is checked
      out now: `git tag v<version> <hash> && git push origin v<version>`.

## Every later upload

1. Raise `appVersionName` (step 4). Repeat the build and check (5), smoke-test (6) and
   bundle (7) steps. Then, in Play Console, upload the new `.aab` to a testing track
   and roll it out (step 10), and promote it to production when you're happy. Once Play
   accepts it, tag it: `git tag v<version> <hash from step 7> && git push origin v<version>`.
2. The upgrade test in step 6 (item 2) uses your kept APK of the previous release.
3. **On your real phone: Back up to a file before you switch between a self-installed build
   and a Play build** (box at the top). Plain Play-to-Play updates keep your data and need
   no backup, but a backup now and then is a good habit anyway.

## What the build checks for you

- No permission beyond AndroidX's own, for every variant and for the test APK, through
  `check` (so an accidental `INTERNET` fails the build).
- A bad version name, and signing details inside any of the repo's own property files, stop
  every build with a plain message. Half-set signing properties, a stray space and a missing
  keystore file stop any release build (never debug work).
- Targets Android 17 (API 37), minimum Android 8 (API 26). Not debuggable.
- **16 KB pages:** the bundled SQLite library (`libsqliteJni.so`) and
  `libandroidx.graphics.path.so` were checked by reading their ELF headers: every LOAD
  segment is aligned to 0x4000 (16 KB) in both 64-bit builds (arm64-v8a and x86_64). The
  32-bit builds aren't subject to the rule. Re-check after upgrading those libraries: read
  the ELF LOAD alignment, use Android Studio's APK Analyzer, or look at the 16 KB checks in
  Play Console's bundle explorer. (`zipalign -P 16` checks something else: where the files
  sit inside the zip.)
- The release is shrunk with R8 and needs no keep rules of its own; see the decisions log.
