# Releasing TeamBayes to Google Play

A checklist for the owner. You don't need to have published an app before. The two
things only you can do are **making the upload key** (step 1) and **using Play Console**
(step 4 onwards). Everything else is a command.

Google's rules change from time to time, so treat the Play Console parts as a guide and
follow what the screen says if it differs.

## 1. Make your upload key (once, and guard it)

Every update you ever publish is signed with this key. Lose it and you'll need Google's
help to reset it, so make it once and back it up (step 7).

Run this from anywhere, **outside the repo**, for example in your home folder:

```sh
keytool -genkeypair -v -keystore ~/teambayes-upload.jks -alias teambayes-upload \
  -keyalg RSA -keysize 2048 -validity 10000
```

What each part means:

- `-keystore ~/teambayes-upload.jks`: the file that holds the key. Keep it out of the repo.
- `-alias teambayes-upload`: a name for the key inside that file. You'll need it again.
- `-keyalg RSA -keysize 2048`: the standard key type and strength. Leave as is.
- `-validity 10000`: days until the key expires (about 27 years). Google needs it to
  last past 2033, so don't shorten this.

`keytool` then asks you:

- **Enter keystore password**: pick a strong one and save it in a password manager.
- **Re-enter new password**: the same again.
- **What is your first and last name? / organizational unit / organization / city /
  state / country code**: these go inside the certificate. Nobody checks them, and you
  can press Enter to skip any except the last question. Use your name or just "TeamBayes".
  If you'd rather not publish your details, don't enter any.
- **Is CN=... correct?** Type `yes`.
- **Enter key password for <teambayes-upload>**: press Enter to reuse the keystore
  password (simplest), or set another and save that too.

## 2. Tell the build where the key is

Open (or create) `~/.gradle/gradle.properties`. That file is in your home folder, not in
the repo, so it can't be committed by accident. Add:

```properties
teambayes.signing.storeFile=/Users/you/teambayes-upload.jks
teambayes.signing.storePassword=the keystore password
teambayes.signing.keyAlias=teambayes-upload
teambayes.signing.keyPassword=the key password (the same, if you pressed Enter)
```

Use your own full path. Never put these in a file inside the repo.

## 3. Build the bundle

Google Play takes an **app bundle** (`.aab`), not an APK.

```sh
./gradlew :app:bundleRelease
```

You'll find it at `app/build/outputs/bundle/release/teambayes-<version>-release.aab`.
If the key isn't set up, the build stops and tells you which property is missing.

To publish an update later, raise `appVersionName` near the top of `app/build.gradle.kts`
(for example `0.1.0` to `0.1.1`). The build works out the `versionCode` Play needs from it,
and Play refuses an upload whose number isn't higher than the last one.

`./gradlew :app:assembleRelease` makes a plain APK. Without the key it's called
`...-release-unsigned.apk` and can't be installed; with the key it's signed and can.

**Before the first upload, test the release build on a spare phone or an emulator** (not
the phone holding your group's games). Shrinking renames and removes code, and a tool
can't fully check it still works. Run through: first-run ranking, a full match day, saving
and resuming a game after closing the app, History edit and delete, Rankings, Players.
Confirm the games still load after an app restart, since that's where a database problem
would show.

## 4. Set up Play Console

1. Sign up at play.google.com/console as a developer. It costs a one-off US$25 and asks
   to verify your identity.
2. Create the app: name **TeamBayes**, language, **App** (not game), **Free**.
3. **Play App Signing**: keep the default. Google holds the real signing key and your key
   is only the *upload* key. That's why losing it isn't fatal.
4. Upload the `.aab` to a testing track (below).

## 5. What Play Console will ask

- **Privacy policy**: Play wants a web link to one. TeamBayes stores everything on the
  phone and sends nothing anywhere, so it's a short page saying so (what's stored: player
  names, games and goals, only on the device; no account, no network, no sharing; the way
  to delete it all is to uninstall). A page on GitHub Pages, or a file in the repo viewed
  on GitHub, is fine.
- **Data safety form**: answer that the app **does not collect or share any user data**.
  It has no network permission and nothing leaves the phone. Also answer "no" to
  encryption-in-transit questions (nothing is in transit). If a question seems to
  conflict with this, re-check rather than guess.
- **App access**: all features work with no login.
- **Ads**: no ads.
- **Content rating**: a questionnaire. TeamBayes has no violence, user-generated sharing
  or purchases, so it should come out as suitable for everyone.
- **Target audience**: adults or a general audience. Don't pick "children" unless you mean
  it, because that triggers extra rules.
- **Store listing**: short and long description, a **512 x 512 icon**, a **1024 x 500
  feature graphic**, and at least two phone screenshots. These are artwork the repo
  doesn't have yet.
- **Government app / financial features / health**: all "no".

## 6. Testing tracks

- **Internal testing**: up to 100 people you list by email, live within minutes, no review.
  Best first stop.
- **Closed testing**: a wider invited group. Google currently requires a new personal
  developer account to run a closed test with at least 12 testers for 14 days before it
  can apply for production. Check the current rule in Play Console; it has changed before.
- **Production**: everyone. Review takes from hours to a few days.

## 7. Back up the key

Copy `teambayes-upload.jks` **and its two passwords** to at least two places you trust:
for instance a password manager (most accept a file attachment) plus an encrypted USB
stick or cloud folder. Don't put it in the repo, a public folder or plain email. If the
key is ever lost or leaked, Play Console lets you ask Google to replace the upload key
(the "Reset upload key" option under App integrity), so it's not the end, but it's a
delay you can avoid.

## Things the build already checks

- The app asks for **no permissions** beyond an internal AndroidX one. The build fails if
  any appear (`verifyAllowedPermissions`), for the release bundle and the test APK too.
- Targets Android 17 (API 37). It isn't marked debuggable. Its native library (SQLite)
  ships 64-bit (arm64-v8a, x86_64) and is built for Google Play's 16 KB page-size rule.
