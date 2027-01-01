# Releasing TeamBayes to Google Play

A checklist the owner can follow alone. Tick each box as you go. Only you can do the
boxes marked **(you)**: making the key and everything in Play Console. The rest is
commands.

Google changes its rules now and then. Where this file describes Play Console, trust the
screen over this page.

## Before you start

- [ ] A computer with this repo, JDK 21 and the Android SDK set up (the same as for
      normal builds: see the README).
- [ ] A Google account you are happy to keep for this app for years.
- [ ] A phone or an emulator that is **not** the phone holding your group's real games.

## 1. Make your upload key, once **(you)**

Every update you ever publish is signed with this key. Make it once and back it up
(step 8). Run this **outside the repo**, for example in your home folder:

```sh
keytool -genkeypair -v -keystore ~/teambayes-upload.jks -alias teambayes-upload \
  -keyalg RSA -keysize 2048 -validity 10000
```

- `-keystore`: the file that holds the key. Never put it in the repo.
- `-alias`: the key's name inside that file. You need it again in step 2.
- `-validity 10000`: days until it expires (about 27 years). Google needs it to last past
  2033, so don't shorten it.

`keytool` asks for a keystore password (save it in a password manager), some certificate
details (nobody checks them; press Enter to skip, or use "TeamBayes"), and a key
password (Enter reuses the keystore password).

- [ ] Key file made, outside the repo.
- [ ] Password(s) saved in a password manager.

## 2. Tell the build where the key is **(you)**

Create or open `~/.gradle/gradle.properties` (in your home folder, not the repo). Add:

```properties
teambayes.signing.storeFile=/full/path/to/teambayes-upload.jks
teambayes.signing.storePassword=the keystore password
teambayes.signing.keyAlias=teambayes-upload
teambayes.signing.keyPassword=the key password
```

Never put these four lines in a file inside the repo. (`.gitignore` also blocks `*.jks`,
`*.keystore`, `*.p12` and `keystore.properties` as a backstop.) For a one-off you can pass
them on the command line instead: `-Pteambayes.signing.storeFile=...` and so on.

- [ ] Four properties set in the user-level file.

## 3. Pick the version

The version is one line near the top of `app/build.gradle.kts`: `appVersionName`, as
`major.minor.patch` (for example `0.1.0`). The build works out `versionCode` itself:
`major * 10000 + minor * 100 + patch`, so 0.1.0 is 100, 0.1.1 is 101 and 0.2.0 is 200.

Play rejects an upload whose `versionCode` isn't higher than every earlier upload, and a
phone refuses to install a lower one over a higher one. **So for every upload, raise
`appVersionName`, even for a fix.** Minor and patch must stay below 100 (the build checks).

- [ ] `appVersionName` raised since the last upload (skip for the very first upload).

## 4. Build and check the bundle

```sh
./gradlew test :app:lintRelease
./gradlew :app:bundleRelease
```

The bundle is `app/build/outputs/bundle/release/teambayes-<version>-release.aab`. Without
the four properties `bundleRelease` stops at once and names the missing ones. (A plain
`./gradlew :app:assembleRelease` without the key makes `...-release-unsigned.apk`, which
can't be installed; with the key it makes an installable signed `...-release.apk`.)

The build also refuses to produce an app that asks for any Android permission beyond
the one AndroidX adds for itself (`DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`, which is
named after the app and gives nothing to anyone else). The test APK, which is never
shipped, may ask only for `REORDER_TASKS`.

- [ ] Tests and lint pass.
- [ ] `.aab` built.

## 5. Smoke-test the release build on a spare phone or emulator

R8 shrinks and renames code, which can break things that tests on the debug build never
see. Every release should get this short run, because tests can't fully replace it:

1. Build the signed APK: `./gradlew :app:assembleRelease` (with the key set).
2. Install it on an emulator or spare phone (`adb install`). If a debug build is there,
   uninstall it first: the signatures differ. **Check which device `adb` is talking to**
   (`adb devices`, then `adb -s <serial> ...`) so you never touch the phone with real games.
3. Walk through: first run (add players, rank them); a full match day (tick, generate, pick,
   confirm, record goals, finish, read the Skill changes); close the app from the recents
   screen mid-game and reopen (the unfinished game comes back); Rankings; Players (rename,
   deactivate, open a player's page and its chart); History (edit a score, delete a game);
   Back up & restore (save a file, restore it, undo); rotate the phone on match day.
4. For an update, also install the new build **over** the old one (`adb install -r`) with
   some data in it, and check the data is still there.
5. Confirm there is no "Load sample players" button (debug builds only), and
   `aapt2 dump permissions <apk>` lists only the app's own `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`.
6. Watch `adb logcat` for crashes and `ClassNotFoundException`, `NoSuchMethodError` or
   serialization errors.

`docs/decisions.md` (the "R8" entries) records what this run found for version 0.1.0.

- [ ] Smoke test done on the release build, with the key you will upload with.

## 6. Set up Play Console **(you)**

1. Sign up at play.google.com/console as a developer (a one-off fee, and identity
   verification).
2. Create the app: name **TeamBayes**, default language, **App** (not game), **Free**.
3. **Play App Signing**: keep the default. Google holds the real signing key; yours is
   only the *upload* key.
4. Fill in the sections Play Console lists under "Set up your app" (step 7).
5. Upload the `.aab` to a testing track (step 9).

## 7. What Play needs that the repo can't supply **(you)**

Drafts of the words are in [docs/store-listing-draft.md](store-listing-draft.md) and
[docs/privacy-policy-draft.md](privacy-policy-draft.md). Edit them before use.

- [ ] **App icon**, 512 × 512 PNG. (The repo has only the launcher icon inside the app.)
- [ ] **Feature graphic**, 1024 × 500 PNG or JPEG.
- [ ] **Phone screenshots**, at least two (Play's limits change: check the form). Take them
      from the release build with invented names, never real players.
- [ ] **Short description** (80 characters at most) and **full description**: drafts ready.
- [ ] **Privacy policy URL**: Play wants a public web page. Publish the policy draft
      somewhere you control (GitHub Pages or the file viewed on GitHub both work) and paste
      its address. Put a real contact address in it first.
- [ ] **Data safety form**. For this app the answers are:
      - Does the app collect or share any of the required user data types? **No.**
      - Is all user data encrypted in transit? Not applicable: the app has no network
        permission and sends nothing. (If the form forces an answer, say the app does not
        collect or transmit data.)
      - Can users ask for their data to be deleted? Everything lives on the phone; uninstalling
        the app deletes it. Backup files the user saved are theirs to delete.
      Re-read each question; if one seems to conflict with this, the question probably
      means something else. Re-check rather than guess.
- [ ] **Content rating** questionnaire: no violence, no user-to-user sharing, no purchases,
      no location. It should come out suitable for everyone.
- [ ] **Target audience**: adults or general. Don't pick children; it triggers extra rules.
- [ ] **Ads**: none. **App access**: no login needed. **News, government, financial,
      health**: all "no".
- [ ] **Contact details**: an email (shown publicly on the listing).

## 8. Back up the key **(you)**

- [ ] Copy `teambayes-upload.jks` **and both passwords** to at least two places you trust
      (for instance a password manager that takes attachments, plus an encrypted USB stick).
      Never the repo, a public folder or plain email.

If the key is lost or leaked, Play Console has a "Request upload key reset" option under
App signing, so it isn't fatal, but it's a delay you can avoid.

## 9. Testing tracks and the closed-test rule **(you)**

- **Internal testing**: up to 100 testers you list by email, live within minutes, no
  review. Best first stop.
- **Closed testing**: a wider invited group.
- **Production**: everyone, after Google's review.

**New personal developer accounts have an extra hurdle.** When this was written, Google's
help page ("Testing requirements for new personal developer accounts", at
support.google.com/googleplay/android-developer/answer/14151465) said accounts created
after 13 November 2023 must run a **closed test with at least 12 testers opted in
continuously for 14 days** before they can apply for production access. **Confirm the
current numbers in Play Console before you plan around them**: the rule has changed before
and may apply differently to you (for instance, organisation accounts are treated
differently). Recruit testers early; the 14 days can't be shortened.

- [ ] Internal test passed on a real phone.
- [ ] Closed test run for the period Play Console currently asks for.
- [ ] Applied for production.

## What the build checks for you

- No permission beyond AndroidX's own (`verifyAllowedPermissions`, for every variant and
  for the test APK), so an accidental `INTERNET` fails the build.
- Targets Android 17 (API 37), minimum Android 8 (API 26). Not debuggable.
- The bundled SQLite library ships for all four ABIs, all 16 KB-page aligned (checked with
  `zipalign -P 16`).
- The release is shrunk with R8 and needs no keep rules of its own; see the decisions log.
