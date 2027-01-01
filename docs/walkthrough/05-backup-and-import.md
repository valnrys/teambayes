# Walkthrough 5: backup and import

This is a guided tour of milestone 5: the app can now save everything to a file and put
it back, and a small laptop tool can turn the original web version's history into such a
file. It's written for someone who knows engineering but is new to Android. Skim section
1 for the shape of it, then dive into whichever part you need. Section 10 is for the
group's organiser, on bringing the web history across. Section 12 answers the questions
that come up most.

It describes the code **as it is** at the end of milestone 5. Where the code and the
docs disagree, this follows the code. Every `File.kt:line` link jumps to the line. The
tabs, Players, History and Rankings are in [walkthrough 4](04-players-history-rankings.md); storage is in
[walkthrough 3](03-saving-games.md); the match-day screens are in [walkthrough 2](02-match-day.md). The Android ideas each
get a short entry in [learning.md](../learning.md#milestone-5-backup-and-import).

---

## 1. The milestone in one page

**What it does.** Until now the games lived only on the phone: uninstall the app and
they were gone. Now **Players → Back up & restore** saves every player and every
finished game to one file, in a place the organiser chooses. **Restore** reads such a
file, says what's in it, asks, and then replaces everything on the phone with it. The
phone keeps a copy of what it replaced, so a restore can be undone until the organiser
says "Keep restored data". On a fresh install, first run has a "Restore from a backup"
link, so a new phone picks up where the old one stopped.

Two more things came with it. A game can now have **no recorded score** and a **source**
(`app` or `import`), because the original web version often stored only who won. And
`tools/webimport` is a laptop script that turns a dump of the web version's tables into
a backup file, so the group's real history can be restored on the phone.

**The flow.**

```
  Players tab ──► "Back up & restore" page ──► Back up to a file ──► (check the file) ──► system file picker ──► write
                              │
                              └──► Restore from a file ──► system file picker ──► read + check the whole file
                                                                   │
                                  "Can't restore this file" ◄──────┤ (one plain sentence; nothing changed)
                                                                   ▼
                                           "Replace everything on this phone?" (counts, dates; what gets
                                           replaced; on an empty phone it is "Restore this backup?", with Restore)
                                                                   │ Replace
                                                                   ▼
                        copy what's here now ──► replace everything in ONE transaction ──► "Undo restore" offered
                        (while that offer stands, "Restore from a file" is switched off)

  First run ──► "Restore from a backup" ──► the same page, Restore only ──► Continue → (to the tabs)
```

Seven ideas carry the whole thing:

- **Nothing changes unless everything worked.** A backup is made and read back before
  the file picker even opens. A restore checks the whole file first, keeps a copy of the
  phone's data, and replaces it in a single transaction. Any failure leaves the old data
  exactly as it was.
- **An undo is only as good as its copy.** The copy made before a restore is the only
  record of what was there before. So while one is kept, a second restore is refused
  until the organiser undoes the first or chooses "Keep restored data", and nothing ever
  writes over it. Whether a copy may be put back at all is kept on disk beside it, and
  anything the app can't vouch for is only ever offered for removal: being wrong can
  cost an undo, never a game.
- **The file picker needs no permission.** The system's own picker hands the app one
  file for as long as it's open. The app declares no new permissions at all.
- **A strict reader.** The file is untrusted input: it might be damaged, hand-edited or
  from a newer app. The reader refuses anything it doesn't fully understand, with one
  plain sentence about the first problem it found.
- **Same data, same bytes.** The writer is deterministic: the same data always gives the
  same text, apart from the time of the export. That makes the file testable line for
  line, and lets a Python script and the Kotlin app agree on it.
- **A writer must accept what its reader accepts.** "Back up" reads its own file back
  before saving, and it stamps the file with the later of the phone's clock and the
  latest time in the data, so a wrong clock can never stop a backup. If a row really
  can't be held, you're told now, not the day you need it.
- **The web import goes through the same door.** The converter writes an ordinary backup
  file, so the phone has one way in, with one set of checks.

**How we know it's right.** On the laptop, 253 new tests run in seconds (section 9): the
app had 599 laptop tests at the end of this milestone (607 after milestone 6), up from
346. They cover every rule the reader enforces, 300 random snapshots that must survive a
round trip, thousands of deliberately damaged files that must never crash the reader or
sneak past it, and the ViewModel's every path through back up, restore and undo. On a
phone or emulator, 46 new instrumented tests run the real database and tap through the
real screens: 130 in all, up from 84. The whole set ran on an emulator at this
milestone's final code: 130 run, 0 failed, 1 skipped (`BalancerTimingTest`, which skips
itself on emulators by design). 96 Python tests check the converter. The engine's 87
tests were unchanged by this milestone. Milestone 6 has since added 8 app, 4 engine and
1 phone test: see [walkthrough 6](06-release.md#8-testing-and-what-was-checked-by-hand).

---

## 2. Games without a score, and where a game came from

**What it's for:** making room for imported games. The web version often recorded only
who won, so the phone's model of a finished game had to allow "winner known, score
unknown".

### `FinalGame`: a nullable score, a source

A finished game used to carry `scoreA` and `scoreB`. It now carries one optional
`Score`, and a `source`:

- [`Games.kt:15-27`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L15-L27) The `Selection` enum gained `UNKNOWN`: nobody knows how an imported
  game's teams were first chosen.
- [`Games.kt:29-36`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L29-L36) `GameSource` is `APP` (entered on this app, or on a phone whose
  backup was restored here) or `IMPORT` (brought across from the web version).
- [`Games.kt:67-89`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L67-L89) `FinalGame` holds `score: Score?` and `source`. The KDoc (the `/**
  … */` comment above a declaration, which tools and readers treat as its documentation)
  says the important thing: only an import can lack a score, and the winner is stored
  separately, so ratings never need the score.

The rules that keep it honest:

- [`Games.kt:362-364`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L362-L364) `requireScoreKept`: an edit may **add** a missing score, or keep
  it missing, but never turn a known score into an unknown one. History can't take a
  score away.
- [`Games.kt:372-376`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L372-L376) `selectionAfterEdit`: an `UNKNOWN` game stays `UNKNOWN` however
  it is edited, the same as `EDITED` and `MANUAL` ones.

### Storage: schema version 2

- [`Entities.kt:61-77`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Entities.kt#L61-L77) `GameEntity` gained `source`, with `@ColumnInfo(defaultValue =
  "'app'")`. `scoreA` and `scoreB` were already nullable (a pending game has none), so a
  final game with both empty needed no new column.
- [`Mapping.kt:89-98`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Mapping.kt#L89-L98) `finalScore()` turns the two nullable columns into one `Score?`.
  Both present is a score, both empty is `null`, and exactly one is an error that
  nothing ever writes, so it fails loudly rather than guess.
- [`Mapping.kt:117-136`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Mapping.kt#L117-L136) `FinalGame.toEntity()`, `toAppearanceEntities()` and
  `StoredPlayer.toEntity()` write rows *exactly as they are*, id, times and all: what a
  restore needs.
- [`TeamBayesDatabase.kt:17`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/TeamBayesDatabase.kt#L17) **The migration.** `SCHEMA_VERSION` is now 2, and
  [`TeamBayesDatabase.kt:19-28`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/TeamBayesDatabase.kt#L19-L28) `MIGRATION_1_2` runs `ALTER TABLE games ADD COLUMN
  source TEXT NOT NULL DEFAULT 'app'`. A column added with a default keeps every row and
  index as they are, so the table isn't rebuilt. Every game already on a phone was
  entered on the app, which is what the default says.
- [`Daos.kt:82-97`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Daos.kt#L82-L97) The DAOs (the interfaces of database queries, explained in
  [walkthrough 3](03-saving-games.md#the-daos-and-transactions)) gained `insertGames`, `getAllFinal` (a one-off read of every final
  game with its appearances, in replay order) and `deleteAll` for games
  ([`Daos.kt:96-97`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Daos.kt#L96-L97)) and for players ([`Daos.kt:18-20`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Daos.kt#L18-L20)). The KDoc warns these are for
  restore only.

**Why it matters for the Kotlin beginner:** the compiler now forces every screen to say
what it does with a missing score. `game.scoreA` no longer exists, so each place that
printed a score had to decide. Section 8 lists them.

---

## 3. The backup file

**What it's for:** one file that holds the whole group's data, simple enough to read,
write and check in both Kotlin and Python.

### What's in it

```json
{
  "format": "teambayes-backup",
  "version": 1,
  "exportedAt": "2027-01-01T18:30:05.120Z",
  "exportedBy": "TeamBayes 0.1.0",
  "players": [
    { "id": "p-ottoline", "name": "Ottoline", "active": true, "startingMu": 25.0,
      "createdAt": "2026-03-05T14:03:23.927Z" }
  ],
  "games": [
    { "id": "g-1", "playedAt": "2026-03-05T12:00:00.000Z", "createdAt": "2026-03-05T14:03:24.665Z",
      "selection": "unknown", "source": "import", "winner": "nonBibs", "score": null,
      "bibs":    [ { "player": "p-bramwell", "goals": 0 } ],
      "nonBibs": [ { "player": "p-ottoline", "goals": 0 } ] }
  ]
}
```

(Simplified: the real file is printed one value per line, and the lists are longer.)

- **Players** with their starting Skill (`startingMu`), because a player's rating is
  *replayed* from it. Every **final game** with its teams and goals. Not the unfinished
  game (when one is waiting on Match day, the success line says it isn't in the file,
  see [walkthrough 6](06-release.md#7-a-backup-that-says-what-it-left-out)), and not the ratings: ratings are never stored, so the file can't
  disagree with itself.
- [`BackupFormat.kt:10-42`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupFormat.kt#L10-L42) The constants: the format name, `BACKUP_VERSION = 1`, and
  the limits. At most 5 MiB (5,242,880 bytes; the screen's sentence says "5 MB"), 2,000
  players, 50,000 games, 64 players a game, 99 goals, ids up to 64 characters, and
  "future" meaning more than a day ahead.
- [`BackupFormat.kt:82-137`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupFormat.kt#L82-L137) `BackupProblem`: every way a file can be refused, as a
  sealed type (a type whose every case is listed in one place, so the compiler can check
  that code handles them all). [`BackupFormat.kt:140-179`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupFormat.kt#L140-L179) `GameReason` lists why a
  single game can be refused.
- The version number is what lets a later app read today's files. A reader accepts
  versions up to its own and refuses a newer one ("This backup was made by a newer
  TeamBayes. Update the app to restore it."). See the decision entries in
  `docs/decisions.md` for why the format is shaped this way.

### The writer: same data, same bytes

- [`BackupCodec.kt:51-65`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupCodec.kt#L51-L65) `encode` writes keys in a fixed order, players sorted by
  creation time then id, games in replay order, and each side sorted by player id.
- [`BackupCodec.kt:159-170`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupCodec.kt#L159-L170) `StoredPlayer.toJson` and [`BackupCodec.kt:172-190`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupCodec.kt#L172-L190)
  `FinalGame.toJson`. The starting Skill goes out with Kotlin's `Double.toString`, which
  is the shortest text that reads back as the very same number (`25.0`, not `25`). That
  is what "bit-exact" means here.
- [`BackupCodec.kt:201-205`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupCodec.kt#L201-L205) Times are written in UTC with three digits of milliseconds,
  whatever the phone's time zone.
- [`BackupCodec.kt:207-272`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupCodec.kt#L207-L272) (the printer and its helpers) A small **hand-written
  printer**. The library's own output can't be made to match Python's
  `json.dumps(indent=2, ensure_ascii=False)` byte for byte, and matching is what lets a
  Python test and a Kotlin test compare the same golden file. The printer is a few dozen
  lines; `quoted` escapes only what JSON requires.
- [`BackupCodec.kt:81-112`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupCodec.kt#L81-L112) `export` stamps the file with the later of the phone's clock
  and the latest time anywhere in the data ([`BackupCodec.kt:114-120`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupCodec.kt#L114-L120) `latestTime`),
  encodes it, and then **reads its own bytes back** with the strict reader, as of that
  same stamp. It hands back `Ready(bytes, summary)` only if they read back as exactly
  what went in; otherwise `Refused(problem)`, the same problem a restore would have
  reported. What's left that can be refused is a row no backup can hold: a name over 60
  characters or with a control character, more than 99 goals, more than 64 players in a
  game, or more players or games than a file allows.

**Why read your own output, and why stamp it with the data's latest time?** A file that
can't be restored is worse than no file: it would sit in a drive folder looking fine for
a year. The reader refuses a game dated more than a day after the file's own
`exportedAt`. Stamping the file with the phone's clock alone would lock people out: a
phone whose clock had been put back, or that had restored a file from a phone with a
fast clock, would refuse to back up data it had just accepted. So the stamp is never
earlier than the data, and dates can't stop an export. That matters beyond the file you
save: the safety copy is itself a backup, so one that failed this way couldn't be kept,
and every restore would fall back to "Can't keep a copy of what's on this phone, so this
restore can't be undone. Replace anyway?" (titled "Replace everything on this phone?"),
with no undo. The price is that a file's date can be later than the real time; it's the
data's own latest time, which is the honest limit.

---

## 4. Reading a file you don't trust

**What it's for:** deciding whether a file is a backup this app can restore, and saying
why not in a sentence a person can act on.

A restore is a one-way door that replaces the whole database, so the reader is
deliberately strict. It has four stages, each cheaper than the next, and the first
failure stops everything.

### Stage 1: size and bytes

- [`ReadLimited.kt:17-31`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/ReadLimited.kt#L17-L31) `readLimited` counts bytes *while* reading and gives up one
  byte past 5 MB, so an endless stream can't fill the phone's memory.
- [`ReadLimited.kt:38-47`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/ReadLimited.kt#L38-L47) `strictUtf8` decodes with `CodingErrorAction.REPORT`: bad
  bytes are an error, not a replacement character. [`BackupCodec.kt:132-145`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupCodec.kt#L132-L145) `decode`
  drops a leading byte-order mark (the invisible character some editors put at the start
  of a file) once.

### Stage 2: is it strict JSON?

- [`StrictJson.kt:19`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/StrictJson.kt#L19) `isStrictJson` is a one-pass checker. Its KDoc says why it
  exists: the JSON library the app uses is *more forgiving* than the rules need. It
  keeps the last of two equal keys and accepts `NaN`. A forgiving reader on a backup
  means a typo can silently change what gets restored. This checker refuses bare words,
  `01`, `1.`, `+1`, trailing commas, single quotes, comments, raw control characters,
  bad escapes, repeated keys (after unescaping), lone surrogates (half of a two-part
  character such as an emoji, which is never valid on its own) and nesting deeper than
  32. A `\u` escape takes only ASCII hex digits ([`StrictJson.kt:144-150`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/StrictJson.kt#L144-L150) `asciiHex`);
  Java's own `Character.digit` would also take fullwidth digits from other scripts,
  which JSON doesn't. It is iterative, with no recursion, so a hostile file of ten
  thousand `[` can't overflow the stack.
- Only then does [`BackupCodec.kt:132-145`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupCodec.kt#L132-L145) `decode` hand the text to the library's tree
  parser (`parseToJsonElement`) and on to the rules.

### Stage 3: the rules

- [`BackupValidator.kt:53-58`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidator.kt#L53-L58) `validateBackup` and [`BackupValidator.kt:69-79`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidator.kt#L69-L79)
  `BackupReader.read`: the format name, then the version. A newer version is refused
  first, *whatever else is in the file*, because a newer app may have changed the rest.
- [`BackupValidator.kt:89-128`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidator.kt#L89-L128) `readVersion1` takes the top-level keys exactly (an
  unknown or missing key is a refusal), checks the limits, and collects players and
  games. It refuses repeated ids and repeated names. Names are compared with
  `lowercase()` after the repository's own tidying (NFC, meaning one standard way of
  storing accented letters, so "é" typed two ways compares equal; trimmed; spaces
  collapsed), the same rule the app applies when someone adds a player.
- [`BackupValidator.kt:144-201`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidator.kt#L144-L201) `game` checks one game: known players, nobody twice,
  both sides non-empty, at most 64 players, goals and scores 0 to 99, a winner, a known
  selection and source. **A score must say the same result as the winner**
  (`SCORE_NOT_WINNER`, [`BackupValidator.kt:164-167`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidator.kt#L164-L167)): the app can't make a file like
  that (with a score, the winner follows it), so one that has it was changed by hand or
  written by a faulty tool, and is refused rather than letting History show a result
  that contradicts itself. On screen: "Game 26 (Dec 10, 2026) has a score that doesn't
  match its winner." A game with *no* score can have any winner.
- [`BackupValidator.kt:203-208`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidator.kt#L203-L208) `checkTime`: no "earliest" date, because someone may
  really record a game from long ago; "future" means more than a day after the *later*
  of the file's own `exportedAt` and the phone's clock. That second half is what lets a
  phone with a wrong clock still restore a good file.
- Whole numbers must be plain digits ([`BackupValidator.kt:251-258`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidator.kt#L251-L258) `wholeOf`): `3.0`,
  `-0` and `007` are refused as goals.
- The private `Refused` exception carries no stack trace ([`BackupValidator.kt:49`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidator.kt#L49)),
  because it's control flow and a hostile file shouldn't cost time building traces. The
  reader never throws anything else: it answers `DecodeResult.Ok` or
  `DecodeResult.Invalid`.

### Stage 4: one sentence

- [`BackupWords.kt:63-79`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupWords.kt#L63-L79) `BackupProblem.sentence` and [`BackupWords.kt:81-102`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupWords.kt#L81-L102) its
  game half turn a problem into a `Words` value (a string resource and its fill-ins, not
  yet looked up). Because `Words` is plain data, [`BackupWordsTest.kt:15-207`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupWordsTest.kt#L15-L207)
  `BackupWordsTest` (8 tests) checks every sentence on the laptop without Android's
  resources.
- The sentences are in [`strings_backup.xml:30-140`](../../app/src/main/res/values/strings_backup.xml#L30-L140). Examples: "This file isn't a
  TeamBayes backup.", "Two players are both called 'Ottoline'." and "Game 13 (14 May
  2026) lists Bramwell twice."
- **Dates are shown in the phone's own format**, so a date in these examples ("14 May
  2026", "Dec 10, 2026") will look different on another phone or in another language.
- Every refusal ends with "Nothing on this phone was changed."

---

## 5. Replacing everything, and the safety copy

**What it's for:** putting a backup's data where the phone's data is, so that a
half-finished restore can never exist.

### The repository

- [`Backup.kt:25-41`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Backup.kt#L25-L41) `BackupRepository` has two operations. `snapshot()` reads every
  player and final game in one read transaction. `replaceAll(snapshot)` writes a whole
  snapshot.
- [`Backup.kt:44-68`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Backup.kt#L44-L68) `RoomBackupRepository.replaceAll` runs inside **one write
  transaction**: refuse if a game is pending, delete all games (the cascade frees their
  appearances), delete all players, insert players, games, appearances. If anything in
  the chain fails, Room rolls the whole thing back, so the old data is still there.
  `PendingGameBlocksRestoreException` is that refusal. An unfinished Match-day game
  blocks a restore, because replacing the players underneath it would leave it pointing
  at people who no longer exist.

### The safety copy

- [`SafetyCopy.kt:22-279`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt#L22-L279) `SafetyCopy` keeps one file, `before-restore.json`, in the
  app's own storage. It is a normal backup file of what the phone held just before a
  restore. **It is never replaced:** it stays until the organiser undoes the restore or
  removes it. There is **one instance for the whole app**, held by `AppContainer`
  ([`AppContainer.kt:23-78`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppContainer.kt#L23-L78)), and it owns the lock (`val lock`, a coroutine `Mutex`,
  which lets one piece of work at a time in) that everything touching the copy holds, so
  two screens' ViewModels and the start-up check can't interleave.
- [`SafetyCopy.kt:183-208`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt#L183-L208) `save` refuses if a copy already exists. Otherwise it writes
  a small note first (see below), then the copy: a temporary file, flushed to disk
  (`fd.sync()` asks the operating system to put the bytes on the disk itself, not leave
  them in a memory buffer), then renamed into place. A rename is all-or-nothing, so the
  copy is either absent or complete, never a torn half. If the note can't be written,
  the restore doesn't start.
- [`SafetyCopy.kt:215-229`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt#L215-L229) `status()` is **the one answer to "is a copy kept?"**: a
  `Status(kept, savedAt, kind)`. The restore block and the offer on the page both follow
  it, so they can never disagree. If the disk can't say, the copy counts as kept (and
  `UNSURE`).
- [`BackupViewModel.kt:931-954`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L931-L954) `keepSafetyCopy` exports the phone's data (which reads
  its own bytes back, so the copy is known to be valid) and saves it. If writing fails,
  the restore stops *before* touching anything. An empty phone has nothing worth
  keeping, so it keeps no copy.
- **What if the phone's data can't be written as a backup at all?** Only a row no backup
  can hold does that (over 99 goals, or a starting skill that isn't a finite number,
  which only a corrupt row could hold; [`BackupCodec.kt:99-112`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupCodec.kt#L99-L112) `export` refuses that
  instead of throwing). Trying again wouldn't help, and without a way out the phone
  could never restore anything again. So the restore question says so and asks plainly:
  "Can't keep a copy of what's on this phone, so this restore can't be undone. Replace
  anyway?", with the reason and a red "Replace anyway" button. Only that yes restores
  with no copy, and then no undo is offered. A copy that fails for a passing reason,
  such as a full disk, still stops the restore.

#### A copy is an undo only once its restore has happened

A copy is written *before* the replace, so for a moment it equals what's on the phone,
and putting it back would be pointless, or worse. The rule the code keeps is: **being
wrong can cost an undo, never a game.** So whether a copy may be offered as "Undo
restore" is kept **on disk**, not in memory, because the app can be killed at any
moment:

- [`SafetyCopy.kt:36-44`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt#L36-L44) A small **note file beside the backup folder** (not in it: a
  folder that refuses to let a file go may refuse new ones as well) says when the copy
  is *not* an undo, or may not be. It is written as a restore starts, cleared by
  `markUndo` ([`SafetyCopy.kt:114-126`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt#L114-L126)) once the replace has committed, and rewritten
  by `markNotRestored` ([`SafetyCopy.kt:128-129`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt#L128-L129)) or `markPutBack`
  ([`SafetyCopy.kt:131-132`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt#L131-L132)) when a failed restore or a finished undo can't remove its
  copy. An undo writes "undoing" first ([`SafetyCopy.kt:134-149`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt#L134-L149) `markUndoing`).
- [`SafetyCopy.kt:215-244`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt#L215-L244) `status()` reads the note with the copy (through `kind()`)
  and returns a `Kind`: `UNDO` (no note), `NOT_RESTORED`, `PUT_BACK` or `UNSURE` (a note
  that can't be read, or left by work that never said how it ended). **Only `UNDO` is
  offered as "Undo restore".** Every other kind is offered only for removing ("Remove
  the copy", shown as "Removing the copy…"), each with wording that is true for it, and
  a blocked restore says "Remove the kept copy before restoring again."
- [`SafetyCopy.kt:99-112`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt#L99-L112) The note is written by `writeNote`, to a temporary name and
  then renamed, for the same all-or-nothing reason as the copy itself.
  [`SafetyCopy.kt:83-89`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt#L83-L89) `changes` goes up each time the object writes or deletes, so a
  page that's showing can look again.

#### Working out where an interrupted restore got to

If the app dies *during* an undo's replace, the transaction rolls back, so the phone
still holds the restored data, but the note says "undoing". Read as "unsure" for good,
the undo could never be done, and the only button would throw away the earlier history.
So the in-progress notes carry a **fingerprint**: [`BackupCodec.kt:67-79`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupCodec.kt#L67-L79)
`BackupCodec.fingerprint` is the SHA-256 of the data's backup text written with no date
or app name. The file lists everything in a fixed order, so the same data always gives
the same fingerprint, and any changed field gives a different one.

- [`SafetyCopy.kt:330-347`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt#L330-L347) `forgetIfNothingToUndo` (the **leftover check**) first
  deletes a copy that holds exactly what's on the phone (the restore never happened, or
  an undo committed but couldn't remove its copy). Otherwise, if the note holds a
  fingerprint ([`SafetyCopy.kt:151-172`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt#L151-L172) `interrupted`), it compares it with the
  phone's.
- **An undo** noted the phone's fingerprint just before it. If the phone still has it,
  the undo almost certainly never committed, and nothing has changed since, so the copy
  is an undo again. A game finished meanwhile changes the fingerprint, and nothing is
  inferred.
- **A restore** noted the fingerprint of the data it would put on the phone. If the
  phone has it (and the copy differs), the restore almost certainly committed, and the
  copy is what was there before: an undo.
- Anything else, and any old note with no fingerprint, stays remove-only.

The honest word is "almost". A restore can't bring the phone back to the noted data
while a copy is kept, but **hand edits can**: if a step's copy also couldn't be removed,
someone could rename, add and delete until the phone holds exactly the noted data again.
The undo then offered re-adds what those edits removed. That is a surprise, never a lost
game. `decisions.md` says this too.

- [`SafetyCopy.kt:281-286`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt#L281-L286) `forgetLeftover` takes the lock first. It runs **as the
  process starts, each time the activity is made fresh** ([`AppContainer.kt:62-78`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppContainer.kt#L62-L78)
  `forgetLeftoverSafetyCopySoon`, called from `TeamBayesApplication.onCreate` and from
  `MainActivity` when there's no saved state), **on every visit to the page**
  ([`BackupViewModel.kt:369-378`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L369-L378) `pageOpened`, not on rotation), and at once when an
  undo or failed restore can't remove its copy. It reads and fingerprints the whole
  database, so it isn't repeated on every read of the status. Nothing waits for it.

#### One lock, and nothing on the page changes inside it

- [`BackupViewModel.kt:866-883`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L866-L883) `withCopy`: every read, write or delete of the copy in
  the ViewModel goes through it. It holds the lock, runs the step, then publishes
  `status()` (`copyKept`, `undoSince`, `copyKind`) and lets go. **The block must not
  touch the rest of the page's state.** It returns a `Step`
  ([`BackupViewModel.kt:796-803`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L796-L803): `Finish`, `AskRestore`, `AskUndo`, or `Nothing`), and
  [`BackupViewModel.kt:805-829`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L805-L829) `end` applies it in one update after the lock is free,
  clearing "busy" together with the outcome or question. So an outcome never shows
  beside a stale offer, and a question never shows while its buttons are still off.
- [`BackupViewModel.kt:255-311`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L255-L311) The ViewModel's KDoc writes the rules down: the copy is
  *absent* or *kept*; it goes to kept only by a confirmed restore on a phone with data;
  and it goes to absent only by "Keep restored data" (or "Remove the copy"), an undo
  after its replace committed, the restore call that wrote it when its own replace then
  fails, or `forgetIfNothingToUndo`.

### Talking to the file picker's files

- [`BackupDocuments.kt:19-45`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupDocuments.kt#L19-L45) `BackupDocuments` is the small interface the ViewModel
  uses to write, read and delete a picked file, so tests use a fake.
- [`BackupDocuments.kt:58-97`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupDocuments.kt#L58-L97) `ContentResolverDocuments` is the real one. It opens the
  output with mode `"wt"` (*write, truncate*), so a shorter backup doesn't leave the
  tail of an older, longer one after it. It asks the file descriptor to sync before
  closing. `delete` handles both `file://` and provider documents. If the file can't
  even be *opened*, it throws [`BackupDocuments.kt:47-48`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupDocuments.kt#L47-L48) `DocumentNotOpenedException`.
  That matters: opening with `"wt"` empties the file, so a failure after opening may
  leave nothing, but a failure before it leaves an older backup, chosen to be saved
  over, whole.

---

## 6. `BackupViewModel`: one thing at a time

**What it's for:** running back up, restore and undo in the right order, and remembering
what happened.

The KDoc ([`BackupViewModel.kt:255-311`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L255-L311)) is the contract, including a list of the
safety copy's states and rules: nothing changes unless everything worked; a restore
never happens without a fresh "yes" that is held in memory only (so a killed app never
restores on its own after being reopened); only one piece of work runs at a time; and
file contents and names are never logged.

### Back up

1. [`BackupViewModel.kt:400-428`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L400-L428) `prepareBackUp` takes a snapshot, runs `export` (which
   reads its own bytes back), and only if that works sets `savePickerName`. The page
   then opens the picker. **The check comes before the picker**, so a refusal never
   leaves a half-made file in someone's drive. The work is a `Job`, and
   [`BackupViewModel.kt:762-794`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L762-L794) `pageClosed` cancels it: leaving the page (Back,
   another tab, the Players tab tapped again) cancels it and forgets the prepared file,
   so the picker can never pop open later from a tap the organiser walked away from.
2. [`BackupViewModel.kt:380-382`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L380-L382) `suggestedFileName`:
   `teambayes-backup-YYYY-MM-DD.json`.
3. [`BackupViewModel.kt:433-484`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L433-L484) `backUpTo` writes the prepared bytes to whatever the
   picker returned. If the write fails *after the file was opened* (which emptied it),
   it tries to delete the file. If it can't, the message says part of a backup may be
   left there ("Couldn't save the backup file, and the file you chose may hold part of
   one. Delete it, then try again. Nothing on this phone was changed."). A file this app
   never opened is never deleted or blamed, because it might be an older backup the
   organiser chose to save over. Normally the bytes prepared before the picker opened
   are reused. Only if Android closed the app while the picker was open, so the prepared
   file is gone, is the phone's data read and checked again. When the file is never
   opened, there are two outcomes: A file that couldn't be opened, or a re-read that
   throws, is `SaveNotOpened`: "Couldn't save the backup file. If an empty file was left
   where you chose, delete it. Nothing on this phone was changed." A re-read that works
   but finds data a restore would now refuse is `CantBackUp` with `fileLeft = true`:
   "Couldn't back up: a restore would refuse the file. …(the reason) If an empty file
   was left where you chose, delete it. Nothing on this phone was changed."

### Restore

1. [`BackupViewModel.kt:493-544`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L493-L544) `restoreFrom` first checks, under the lock, that no
   copy is in the way (else `UndoFirst` or `RemoveCopyFirst`, with the offer published
   at the same time; [`BackupViewModel.kt:885-893`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L885-L893) `blockedBy`), then reads the picked
   file (limited to 5 MB), decodes it, and either refuses with a sentence or asks a
   `RestoreQuestion`: what's in the file, and what it will replace. An empty phone is
   told "There's nothing on this phone yet, so nothing will be replaced." If the phone's
   data can't be copied, the question is the "Replace anyway?" one above. The question
   doesn't claim dates that haven't happened: it says "It was saved on …" only if that
   time has passed by this phone's clock, else "The file is dated …", and if the file's
   latest game is more than a day ahead of the clock it adds "Some games are dated after
   today. A phone's clock was probably wrong." The file still restores.
2. [`BackupViewModel.kt:546-610`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L546-L610) `confirmRestore` takes the yes. Under the lock it
   checks **again** that no copy is in the way (the question may be minutes old), checks
   for a pending game, and checks that the phone still holds the numbers of players and
   games the question described (players added on another tab, say: a yes to "replaces 2
   players" must not replace 3 without asking again). If not, it asks again with the
   true numbers.
3. **A yes runs to the end.** From the moment it starts changing anything, the restore
   runs inside `withContext(NonCancellable)` (a block that keeps running even if the
   screen that started it goes away): write the copy, replace, mark the copy an undo
   (`markUndo`), and if the replace fails, remove the copy this call made. The reason is
   a real Android quirk: on Android 8 to 11, Back on the last screen finishes the
   activity and clears its ViewModel, which would cancel the work part-way and leave a
   copy equal to the phone. A game finished on return would then make it look like a
   real "before", with an "Undo" that wiped that game. Cancelled *before* the copy is
   written, nothing is left. If the page was left before the yes finished, a question it
   re-asks is dropped (page visits are counted, `visit`), but its outcome, such as
   "Restored…", still shows on return.
4. [`BackupViewModel.kt:642-663`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L642-L663) `removeFailedRestoresCopy`: if the replace fails and
   the copy can't be removed, it tries once more through the leftover check, and
   otherwise writes "not restored" to the note. The page then says "Couldn't restore the
   backup. Nothing on this phone was changed, but the copy made before restoring
   couldn't be removed." (`RestoreFailedCopyLeft`) and offers only "Remove the copy",
   never an undo of a restore that didn't happen.
5. [`BackupViewModel.kt:612-616`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L612-L616) `cancelRestore` drops the question. Nothing was
   written.

### Undo

- [`BackupViewModel.kt:620-633`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L620-L633) `askUndo` reads the safety copy under the lock and
  asks, with *its* counts ("This puts back the 12 players and 40 games that were on this
  phone before the restore…"). It only asks for a copy whose kind is `UNDO`.
- [`BackupViewModel.kt:677-734`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L677-L734) `confirmUndo` re-reads the copy first and, if it no
  longer holds what the question described, asks again instead of putting back something
  else. Then it fingerprints the phone, writes "undoing" with it (`markUndoing`; if that
  can't be written, nothing changes), and, inside `NonCancellable` (see above), replaces
  everything with the copy. If the replace fails, the copy is an undo again (`markUndo`)
  and the offer stays. Only after it committed is the copy deleted. If the delete fails,
  it tries once more, and otherwise notes "put back": "Put back 12 players and 40 games
  from before the restore, but the copy couldn't be removed afterwards. Remove it
  below." (`UndoneCopyLeft`).
- [`BackupViewModel.kt:741-760`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L741-L760) `keepRestored` is "Keep restored data", and "Remove the
  copy" for a copy that can't be put back. It keeps the page busy ("Keeping the restored
  data…" or "Removing the copy…") until the copy is gone, so no Undo or Restore can
  sneak in between. If the delete fails, the page says "Couldn't remove the kept copy.
  Try again." (`KeepFailed`).
- The offer is found again when the page reopens, even after the app was closed, because
  the copy and its note are real files and `status()` reads them.
- An unfinished Match-day game blocks an undo for the same reason it blocks a restore.
- **While a copy is kept, Restore is off.** The page switches "Restore from a file" off
  and says "Undo the last restore or choose Keep restored data before restoring again."
  (or "Remove the kept copy before restoring again." for a copy that can only be
  removed). The ViewModel refuses too, at the pick and again at the yes. "Back up" stays
  available. Why: a second restore would overwrite the first's copy, and "Undo" would
  then put back the *restored* data instead of the original.
- [`BackupViewModel.kt:762-794`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L762-L794) `pageClosed` (leaving the page, not rotating; a second
  call for the same closing does nothing) stops a backup being prepared, a file being
  read and the copy being read for an undo, and drops every open question, refusal and
  its yes. A restore, undo or keep already under way finishes: it is quick, and it's
  what the organiser said yes to. Jobs start through [`BackupViewModel.kt:831-842`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L831-L842)
  `launchWork`, so the ViewModel knows which job set "busy" and clears it only for work
  it actually stopped.

### Outcomes

- [`BackupViewModel.kt:63-147`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt#L63-L147) `BackupOutcome` is a sealed type with one case per way a
  request can end, including `RestoreFailedCopyLeft`, `UndoneCopyLeft`, `KeepFailed`,
  `RemoveCopyFirst` and `SaveNotOpened`. A sealed type makes "did I say something for
  every case?" a compile-time question, and the outcomes test
  ([`BackupWordsTest.kt:110-137`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupWordsTest.kt#L110-L137)) builds its list from the sealed type itself, so a new
  case without a sentence fails it.

---

## 7. The page, and where it lives

**What it's for:** the screens around all that, with no permission and no navigation
library.

- [`BackupScreen.kt:74-149`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupScreen.kt#L74-L149) `BackupRoute` wires the page to the system.
  `rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(...))` and
  `OpenDocument()` are the two pickers. Each gives back a `Uri`, or `null` if the person
  backed out. Launching can throw `ActivityNotFoundException` on a phone with no file
  picker, and that becomes "This phone has no file picker to open, so backups can't be
  saved or restored here."
- [`BackupScreen.kt:108-113`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupScreen.kt#L108-L113) One `DisposableEffect` (Compose's "do this when this
  enters the screen, and undo it when it leaves") does both ends. Entering the page it
  calls `pageOpened()`, which runs the leftover check (see section 5). When the page
  leaves the screen, `onDispose` calls `pageClosed()`, unless the activity is only being
  recreated (a rotation is not leaving). That is what cancels a backup being prepared.
- The Restore picker lists every file (`"*/*"` after `application/json`), because file
  managers often label a backup as plain text. The reader decides what's a backup.
- [`BackupScreen.kt:151-178`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupScreen.kt#L151-L178) `BackupScreen` and [`BackupScreen.kt:180-258`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupScreen.kt#L180-L258)
  `PageContent` draw it from plain state. Buttons are disabled while work runs. Restore
  is also off while a game is pending (an unfinished game blocks a restore; backing up
  is still fine) and while a copy is kept. On first run an offer shows too, should a
  copy somehow be kept there, so it can be decided. Headings are marked as headings for
  TalkBack.
- [`BackupScreen.kt:324-349`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupScreen.kt#L324-L349) `LeftCopyOffer` is the card for a copy that can't be put
  back. It is worded for which kind it is ("A restore didn't go ahead, and the copy of
  this phone's data made before it couldn't be removed. Remove it before restoring
  again."; "The last restore was undone, but the copy it put back couldn't be removed.
  Remove it before restoring again."; or, when the app can't tell, "A copy of this
  phone's data from an earlier restore is kept. This app can't tell whether putting it
  back would be right, so it only offers to remove it.") and offers only "Remove the
  copy".
- [`BackupScreen.kt:351-420`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupScreen.kt#L351-L420) The three dialogs: "Restore this backup?" (or "Replace
  everything on this phone?" when something will be replaced), "Can't restore this file"
  and "Undo the restore?".
- [`BackupEntry.kt:42-72`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupEntry.kt#L42-L72) `BackupPage` is one saved flag, "is the page open?", with a
  `Saver` so it survives rotation. It closes itself when the Players tab is asked for
  its list.
- [`BackupEntry.kt:78-104`](../../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupEntry.kt#L78-L104) `BackupEntryRow` is the row at the bottom of the Players
  list: "Back up & restore", with "Save your players and games to a file, or put them
  back from one."
- [`AppShell.kt:185-227`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L185-L227) In `AppShell`, the Players tab shows either its list or this
  page, each inside its own `SaveableStateProvider` slot, "players" and "backup"
  (Compose keeps each slot's remembered state while another is showing). The list's
  scroll position is kept while the page is open, and so is the page's own remembered
  state while you look at the list.
- [`PlayersRoute.kt:137-150`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersRoute.kt#L137-L150) `PlayersRoute` does the same for the list and a player's
  page ("list" and "detail").
- [`TeamBayesApp.kt:63-64`](../../app/src/main/kotlin/io/github/valnrys/teambayes/TeamBayesApp.kt#L63-L64) First run: a saved flag `restoring`. When set, `BackupRoute`
  shows with `firstRun = true`, so only Restore appears and the back button says "← Add
  players instead". Closing it after a restore moves on to the tabs if any player now
  exists ([`TeamBayesApp.kt:73-87`](../../app/src/main/kotlin/io/github/valnrys/teambayes/TeamBayesApp.kt#L73-L87)). [`AddPlayersStep.kt:56-70`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/AddPlayersStep.kt#L56-L70) `AddPlayersStep` shows
  the "Restore from a backup" link.

---

## 8. Other screens that learned about missing scores

**What it's for:** every place that used to print a score now has to say what it does
when there isn't one.

### History

- [`HistoryRoute.kt:355-382`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryRoute.kt#L355-L382) `ScoreLine` shows the score, or "Score not recorded", with
  an "Imported" label for a game whose source is `import`. It's a `FlowRow` (a row that
  wraps onto a new line when it runs out of width), so it wraps on large text.
- [`GameDraft.kt:71`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameDraft.kt#L71) `GameDraft.unrecordedWinner` is set for a game with no score. The
  winner is then **chosen**, not worked out, goals count for scorers only, and saving
  stores no score.
- [`GameEditPage.kt:238-277`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameEditPage.kt#L238-L277) `UnrecordedScore` is the edit page's replacement for the
  score boxes: three radio choices ("Bibs won", "Draw", "Non-bibs won"), the hint "Goals
  count for scorers only until you add the score.", and an "Add the final score" button.
- [`GameDraft.kt:243-258`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameDraft.kt#L243-L258) `scoreAdded` turns the game into an ordinary one: the typed
  score starts from the goal tally, and from then on the winner follows the score.
  [`GameDraft.kt:260-268`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameDraft.kt#L260-L268) `scoreRemoved` undoes that before saving ("Back to score not
  recorded"); [`HistoryViewModel.kt:68-73`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryViewModel.kt#L68-L73) `canRemoveScore` allows it only for a game
  stored without a score, because storage would refuse it for any other.
- Opening and saving an unscored game unchanged stores no score and the same winner.

### Rankings

- [`RankingsViewModel.kt:70-85`](../../app/src/main/kotlin/io/github/valnrys/teambayes/rankings/RankingsViewModel.kt#L70-L85) `RankingsViewModel` now also watches the final games
  and sets `someScoresUnrecorded` when any has no score. [`RankingsScreen.kt:111`](../../app/src/main/kotlin/io/github/valnrys/teambayes/rankings/RankingsScreen.kt#L111) The
  screen then shows "Goals count only games where scorers were recorded." under the
  table, because missing goals count as 0.

### The done step

- [`MatchDayViewModel.kt:194`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L194) `DoneResult(winner, score?)` is now the done step's
  result in place of `MatchResult`. [`DoneStep.kt:170-173`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/DoneStep.kt#L170-L173) `doneResult()` and
  `toDoneResult()` convert (`MatchResult` still exists: it is what the scoring code
  hands over, and `toDoneResult()` turns it into a `DoneResult`). A game finished on the
  app always has a score, so a missing one appears only if a restore swapped the game
  for an imported one while the done step was open.

### Players

- [`PlayerList.kt:258-262`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerList.kt#L258-L262) The rename field now keeps its own `TextFieldValue` so the
  cursor starts **at the end** of the name. Before, typing went in front.
- [`Names.kt:21-31`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Names.kt#L21-L31) `cutName` cuts a typed name to 60 UTF-16 units (Kotlin's counting
  unit for text, in which an emoji like 🏆 takes two) without splitting a character: an
  emoji that would straddle the limit is left out whole, because half an emoji is a
  broken name that a backup would refuse. The Add and Rename fields use it.
- The notice for a roster change now reads "A player in these teams was deactivated or
  removed, so the teams were cleared."

---

## 9. Testing

**What it's for:** proving the file can't lose or corrupt data, on the laptop as much as
possible.

### On the laptop

At the end of this milestone the count, from the `@Test` annotations in the files, was
**599 app tests on the laptop** (346 before it), **87 engine tests** (unchanged), **130
on a phone or emulator** (84 before) and **96 Python tests** for the converter. The
phone tests were all run on an emulator against this milestone's final code: **130 run,
0 failed, 1 skipped**. The skipped one is `BalancerTimingTest`, which only means
anything on a real phone and skips itself on an emulator by design. (130 is also the
number of `@Test` annotations: the run counts the skipped one.) Milestone 6 has since
added 8 app tests, 4 engine tests and 1 phone test, making 607, 91 and 131; its own run
is described in [walkthrough 6](06-release.md#8-testing-and-what-was-checked-by-hand).

- **`BackupValidationTest`** ([`BackupValidationTest.kt:23-594`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidationTest.kt#L23-L594), 51 tests) is the
  rulebook: a score that contradicts its winner is refused, naming the game; a file over
  5 MB ([`BackupValidationTest.kt:33`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidationTest.kt#L33)), bytes counted not characters
  ([`BackupValidationTest.kt:40`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidationTest.kt#L40)), a repeated key anywhere
  ([`BackupValidationTest.kt:139`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidationTest.kt#L139)), nesting too deep without blowing the stack
  ([`BackupValidationTest.kt:151`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidationTest.kt#L151)), a newer version refused whatever else is in the
  file ([`BackupValidationTest.kt:191`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidationTest.kt#L191)), names unique beyond A to Z
  ([`BackupValidationTest.kt:300`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidationTest.kt#L300)), the future measured from the *later* of the file's
  date and the phone's clock ([`BackupValidationTest.kt:404`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidationTest.kt#L404)), and "the first problem
  in the file is the one reported" ([`BackupValidationTest.kt:573`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupValidationTest.kt#L573)).
- **`BackupRoundTripTest`** ([`BackupRoundTripTest.kt:12-70`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupRoundTripTest.kt#L12-L70), 5 tests): the same data
  always gives the same text ([`BackupRoundTripTest.kt:14`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupRoundTripTest.kt#L14)), and **300 random
  snapshots** round-trip exactly, ratings included ([`BackupRoundTripTest.kt:33`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupRoundTripTest.kt#L33)).
  [`RandomSnapshots.kt:24-104`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/RandomSnapshots.kt#L24-L104) `RandomSnapshots` builds valid data in odd alphabets,
  accents that are one character or two, emoji, and names with quotes and backslashes.
- **`BackupFuzzTest`** ([`BackupFuzzTest.kt:16-125`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupFuzzTest.kt#L16-L125), 1 test): 40 seeds × 100 random
  damages to valid files (a flipped byte, a cut, a replaced value, a deleted span, two
  swapped values). The reader must never throw, and anything it *accepts* is checked
  against the rules by independent code in the test, not the reader's own, including
  that every accepted score agrees with its winner.
- **`BackupExportTest`** ([`BackupExportTest.kt:23-198`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupExportTest.kt#L23-L198), 5 tests): whatever the
  repository can hold either exports to a file that restores identically, or export
  refuses with the reason a restore would give ([`BackupExportTest.kt:27`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupExportTest.kt#L27)); a phone
  with the wrong clock, either way, can always restore its own export
  ([`BackupExportTest.kt:61`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupExportTest.kt#L61)); a clock put back after a game was saved still exports,
  stamped with the game's time ([`BackupExportTest.kt:82`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupExportTest.kt#L82)); and a backup from a
  fast-clock phone, restored on a right-clock one, backs up and restores again
  ([`BackupExportTest.kt:94`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupExportTest.kt#L94)). The last two pin the rule that the app's own export must
  always be restorable, whatever the clock says.
- **`BackupGoldenTest`** ([`BackupGoldenTest.kt:17-163`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupGoldenTest.kt#L17-L163), 4 tests) re-encodes the
  converter's committed file and compares it line for line.
  [`WebImportContractTest.kt:37-173`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/WebImportContractTest.kt#L37-L173) **`WebImportContractTest`** (7 tests) reads the
  same file, replays it, and compares every player's mu and sigma with an openskill
  reference to 1e-9 and the tallies exactly ([`WebImportContractTest.kt:72`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/WebImportContractTest.kt#L72),
  [`WebImportContractTest.kt:101`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/WebImportContractTest.kt#L101)).
- **`ReadLimitedTest`** ([`ReadLimitedTest.kt:11-76`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/ReadLimitedTest.kt#L11-L76), 6 tests): an endless stream stops
  one byte past the limit ([`ReadLimitedTest.kt:33`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/ReadLimitedTest.kt#L33)), a stream that trickles a byte at
  a time is still read whole ([`ReadLimitedTest.kt:40`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/ReadLimitedTest.kt#L40)).
- **`BackupViewModelTest`** ([`BackupViewModelTest.kt:144-1889`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L144-L1889), 111 tests) drives
  every path with fakes: the check before the picker ([`BackupViewModelTest.kt:213`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L213)), a
  refusal making no file ([`BackupViewModelTest.kt:246`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L246)), a failed write deleting the
  picked file ([`BackupViewModelTest.kt:260`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L260)), a file that couldn't be opened being
  left whole ([`BackupViewModelTest.kt:276`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L276)), the copy written before the replace
  ([`BackupViewModelTest.kt:465`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L465)), a failed copy stopping the restore
  ([`BackupViewModelTest.kt:1720`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L1720)), the undo offer surviving the app being closed
  ([`BackupViewModelTest.kt:1764`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L1764)). The rule that a kept copy is never overwritten has
  its own tests: a restore while an undo is on offer is refused and the first copy is
  intact ([`BackupViewModelTest.kt:501`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L501)), a second attempt then an undo puts back
  exactly what was there ([`BackupViewModelTest.kt:529`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L529)), and a restore confirmed while
  a copy is kept never reaches the steps that could fail
  ([`BackupViewModelTest.kt:547`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L547)). The lock and the "nothing changes inside it" rule
  are proved by **stepped tests**: the file's `Stepper`
  ([`BackupViewModelTest.kt:124-141`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L124-L141)) is an io dispatcher that runs nothing until the
  test says, one task per step, so every switch to io is a pause at which the test can
  look at the page (`runChecking`). Separately, one test interleaves the start-up forget
  with a restore tapped at once ([`BackupViewModelTest.kt:1170`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L1170)), and another starts a
  second ViewModel mid-restore and shows it waits for the lock
  ([`BackupViewModelTest.kt:1603`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L1603)). Others pin the question being dropped and re-asked:
  leaving the page drops an open restore question and its yes
  ([`BackupViewModelTest.kt:622`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L622)), and an undo question whose copy changed is asked
  again, not acted on ([`BackupViewModelTest.kt:684`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L684)). Others pin "Replace anyway"
  ([`BackupViewModelTest.kt:1557`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L1557)) and leaving the page while a backup is being
  prepared ([`BackupViewModelTest.kt:1846`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/BackupViewModelTest.kt#L1846)).
- **`SafetyCopyTest`** ([`SafetyCopyTest.kt:19-142`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/SafetyCopyTest.kt#L19-L142), 12 tests): a save never replaces
  an earlier copy ([`SafetyCopyTest.kt:55`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/SafetyCopyTest.kt#L55)), a failed save leaves no copy and no half
  file ([`SafetyCopyTest.kt:66`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/SafetyCopyTest.kt#L66)), a copy stamped at or before 1970 is still kept, with
  no time ([`SafetyCopyTest.kt:79`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/SafetyCopyTest.kt#L79)), and delete removes leftover temporary files
  ([`SafetyCopyTest.kt:129`](../../app/src/test/kotlin/io/github/valnrys/teambayes/backup/SafetyCopyTest.kt#L129)).
- **`SharedRulesTest`** ([`SharedRulesTest.kt:18-98`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/SharedRulesTest.kt#L18-L98), 5 tests) reads
  `shared-rules.json`: names, ids and numbers that the phone's reader and the Python
  converter must treat alike. The Python tests read the same file, and a Python test
  checks the two copies are identical, so a rule changed on one side alone fails.
  **`NamesTest`** ([`NamesTest.kt:7-48`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/NamesTest.kt#L7-L48)) gained a test that `cutName` never splits an
  emoji ([`NamesTest.kt:26`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/NamesTest.kt#L26)).
- **Fakes with gates** again, as in [walkthrough 3](03-saving-games.md#on-the-laptop-fakes-with-gates): the in-memory repositories gained
  the restore operations.

The Python side is `tools/webimport/test_convert.py` (96 tests), run with `python3 -I -m
unittest discover -s tools/webimport`. Its invented dump covers every kind of row the
converter skips.

### On a phone or emulator

- **`BackupRepositoryTest`** ([`BackupRepositoryTest.kt:28-238`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/BackupRepositoryTest.kt#L28-L238), 8 tests) on the real
  database: a snapshot leaves out the pending game ([`BackupRepositoryTest.kt:99`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/BackupRepositoryTest.kt#L99)); a
  restored snapshot gives identical players, games and ratings
  ([`BackupRepositoryTest.kt:110`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/BackupRepositoryTest.kt#L110)); a pending game blocks a restore and nothing changes
  ([`BackupRepositoryTest.kt:162`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/BackupRepositoryTest.kt#L162)); and a failure part-way (a ghost player, a repeated
  game id, a repeated name) leaves the old data untouched
  ([`BackupRepositoryTest.kt:174`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/BackupRepositoryTest.kt#L174)).
- **`BackupNameRulesTest`** ([`BackupNameRulesTest.kt:26-123`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/BackupNameRulesTest.kt#L26-L123), 3 tests): the backup
  reader's idea of "the same name" must be at least as strict as the database's index.
  It checks this on real SQLite, including 300 random lists
  ([`BackupNameRulesTest.kt:106`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/BackupNameRulesTest.kt#L106)).
- **`BackupFileRoundTripTest`** ([`BackupFileRoundTripTest.kt:52-227`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/BackupFileRoundTripTest.kt#L52-L227), 4 tests): a
  backup file restores identical players, games and ratings on another phone
  ([`BackupFileRoundTripTest.kt:139`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/BackupFileRoundTripTest.kt#L139)); a restore keeps a copy and undo puts it back
  ([`BackupFileRoundTripTest.kt:169`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/BackupFileRoundTripTest.kt#L169)); first run goes on to the tabs
  ([`BackupFileRoundTripTest.kt:195`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/BackupFileRoundTripTest.kt#L195)); and a picked file that can't be opened is
  reported as not opened and left whole ([`BackupFileRoundTripTest.kt:119`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/BackupFileRoundTripTest.kt#L119)).
- **`BackupScreenTest`** ([`BackupScreenTest.kt:42-261`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/BackupScreenTest.kt#L42-L261), 14 tests): the confirmation
  shows the summary and says everything is replaced ([`BackupScreenTest.kt:89`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/BackupScreenTest.kt#L89)), a
  refusal says why ([`BackupScreenTest.kt:115`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/BackupScreenTest.kt#L115)), "Replace anyway" appears when no copy
  can be kept ([`BackupScreenTest.kt:106`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/BackupScreenTest.kt#L106)), Restore is off while an undo is on offer
  but Back up stays on ([`BackupScreenTest.kt:185`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/BackupScreenTest.kt#L185)), buttons are off while busy
  ([`BackupScreenTest.kt:224`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/BackupScreenTest.kt#L224)), and the Players list opens the page and Back returns to
  it ([`BackupScreenTest.kt:242`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/BackupScreenTest.kt#L242)). A copy that can't be put back is offered only for
  removing, in words for its kind ([`BackupScreenTest.kt:194`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/BackupScreenTest.kt#L194)).
- **`LeftoverCheckTest`** ([`LeftoverCheckTest.kt:35-124`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/LeftoverCheckTest.kt#L35-L124), 4 tests) runs the leftover
  check through the real `AppContainer`, real Room and real files. It starts the check
  the way the app does and then joins the job it returns
  (`forgetLeftoverSafetyCopySoon()` gives back its `Job` for this; the app itself never
  waits), so there is no polling and no sleeping. A copy that changed nothing is
  forgotten ([`LeftoverCheckTest.kt:71`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/backup/LeftoverCheckTest.kt#L71)); an undo stopped before it committed is an
  undo again; a restore that committed before its note was cleared is an undo; and a
  note that no longer matches the phone stays remove-only.
- The existing migration test was extended: it seeds a version-1 game with no score and
  an unknown selection ([`MigrationTest.kt:97`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/MigrationTest.kt#L97)).

### What was checked by hand

On the emulator, against the final code, by hand: back up, restore, undo and keep; the
invented web file on a cleared app; leaving the page mid-read and mid-restore; a
force-stop in the middle of an undo (afterwards Undo was offered again, and worked);
five cold starts with a game in progress; and rotation and font scale 1.5. On the backup
page, a restore shows the outcome line, then the Undo offer card with "Keep restored
data" and "Undo restore", and under Restore the red line "Undo the last restore or
choose Keep restored data before restoring again.", with the Restore button off.

The release build (shrunk and signed) was run with this code in milestone 6: see
[walkthrough 6](06-release.md#8-testing-and-what-was-checked-by-hand).

### The emulator, not your phone

Unchanged from [walkthrough 3](03-saving-games.md#the-emulator-not-your-phone), and important now that there is a restore button. **Run
instrumented tests on an emulator or a spare phone, never on the phone that holds the
group's games.**

---

## 10. For the organiser: bringing the web history across

**What this is:** the group's real games live in the original web version's database.
This is how they get onto the phone. It is slow on purpose: a restore replaces
everything on the phone it's done on.

The step-by-step instructions, with the exact commands, are in
[`tools/webimport/README.md`](../../tools/webimport/README.md). This is the shape of it.

1. **Make the dump yourself.** One `psql` command on your laptop reads the web database
   and writes one file with three tables. You paste the database's connection string
   into your terminal for that session only; it is never saved in a file and never goes
   in the repo. The command changes nothing in the database.
2. **Keep the dump outside the repo.** It has real names. The converter refuses any
   input or output path inside a git repository, and `.gitignore` blocks dump, backup
   and tallies file names (and the phone's safety-copy name) anywhere in the repo as a
   second net.
3. **Run the converter.** `python3 -I tools/webimport/convert.py` reads the dump and
   writes two files: the backup, and `reference-tallies.json` (each player's games,
   wins, draws, losses, goals and recent form, worked out the web's way). It asks where
   the games were played (`--zone`), because the web stored only a date: each game
   becomes noon that day.
4. **Read what it says.** It prints the counts, the first and last game date, and every
   row it skipped: unfinished games, finished games with no winner, games with half a
   score, empty teams. It also prints a `Note:` line for each game whose recorded score
   says a different result from the web's recorded winner (a 1-3 marked as a win for
   team a, say), and a count in its summary. For those it keeps the winner, which is
   what the web's rankings counted, and **leaves the score out**: the phone then shows
   "Score not recorded", keeping the goalscorers. The phone refuses a file holding a
   score that contradicts its winner, so the converter never writes one. A name clash
   (two players differing only by capitals), a name over 60 characters, or a name with
   an invisible control character or half an emoji stops it before it writes anything,
   naming the player by id; fix it in the web version first. The converter and the
   phone's reader share one table of such cases (`shared-rules.json`), tested on both
   sides, so what the converter accepts the phone accepts.
5. **Try the restore on an emulator first**, not your real phone. Restore the file, then
   compare Rankings with the tallies file: games, wins, draws, losses, goals and the
   last five results should match exactly.
6. **Then your real phone.** It needs no unfinished game on Match day. The phone keeps a
   copy of what it replaced, so the restore can be undone until you choose "Keep
   restored data". Until you do one or the other, "Restore from a file" stays switched
   off, so a second try can't overwrite that copy.

**What won't match: Skill numbers.** The phone's rating model is deliberately different
from the web version's, and every imported player starts at the same value (25). So
Skill on the phone will not equal the web's, and two close players may swap places.
Games played, wins, draws, losses, goals and form *will* match. Don't use Skill to check
the import.

**What the imported games look like.** The web mostly didn't record scores or goals.
Those games show "Score not recorded" with an "Imported" label; their winner is kept,
and missing goals count as 0. So are games whose web score contradicted the web's
winner: the winner is believed, the score dropped. You can add the final score to any of
them on History.

---

## 11. Known gaps

- **Release signing and shrinking arrived in milestone 6.** See [walkthrough 6](06-release.md) and
  [docs/release.md](../release.md).
- **The bottom bar stays visible in landscape.** It hides for the keyboard but not when
  the phone is turned on its side, which leaves match day a short list to scroll.
- **A player's Skill can be negative.** Skill is `(mu − 2 × sigma) × 40`
  ([`Skill.kt:14`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Skill.kt#L14)): a cautious score that subtracts two uncertainties. Rankings and the
  chart just show the minus sign.
- **A restore replaces; it never merges.** Two phones' histories can't be combined.
  Whichever backup you restore wins.
- **Backups are only made when someone asks.** There's no reminder and no schedule. The
  page says the phone's own backups leave the app out, so a lost phone loses everything
  since the last file.
- **The file is plain text.** It holds the players' names and isn't encrypted. The page
  says to keep it somewhere private.
- **A kept copy that can't be put back must be removed by hand.** If a restore fails and
  its copy can't be deleted, or an undo's copy can't be deleted, or the note can't be
  read, the page offers only "Remove the copy" and blocks restoring until then. That can
  cost an undo, never a game.
- **Working out an interrupted restore is "almost certain", not proof.** The fingerprint
  check can be wrong only if someone hand-edits the phone's data back to exactly the
  noted state while a copy is also stuck. The undo then offered re-adds what those edits
  removed: a surprise, never a lost game.
- **Only one undo, and it must be settled.** The safety copy holds just the data from
  before the last restore, it's gone once you choose "Keep restored data", and you can't
  restore again until you've chosen. That is on purpose: a second restore would
  otherwise overwrite the only copy of the original.
- **A backup's date can be later than the clock.** The file is stamped with the later of
  the phone's clock and its latest game, so a phone with a wrong clock still backs up.
- **The replay grows with history.** Every change replays every final game. Rankings,
  Players and the done step each ask for their own replay.
- **Rankings lists only players with a final game.**

---

## 12. Questions you might ask

**Why a file, and not automatic cloud backup?** The app is offline on purpose and asks
for no permissions. A file the organiser chooses works with any drive app on the phone
and needs no account. Android's own backup of app data is switched off on purpose
(`allowBackup="false"`), so this file is the only way out, and the page says so.

**Why does "Back up" check the file before the picker opens?** A file made and then
found unrestorable is worse than no file. Checking first means a refusal leaves nothing
behind in anyone's drive.

**Why is "Restore from a file" greyed out?** A restore is waiting to be settled, or a
kept copy is waiting to be removed. The copy made before it is the only record of what
was on the phone, and a second restore would overwrite it. Choose "Undo restore" or
"Keep restored data" first. "Back up" still works.

**What is "Replace anyway?"** The phone holds a row no backup file can hold (more than
99 goals for a player in a game, say), so it can't keep a copy to undo with. It asks,
says why, and only an explicit yes restores, with no undo afterwards. Without it the
phone could never restore anything.

**Why does the file's date sometimes look later than today?** The export is stamped with
the later of the phone's clock and the latest time in the data. If a clock was wrong
when a game was saved, a stamp from the clock alone would make the phone refuse its own
backup.

**I picked an old backup to save over, and it failed. Is the old one gone?** No. The app
deletes a picked file only if it was opened for writing, which is what empties it. If
the file couldn't even be opened, the older backup is left as it was.

**Why not the library's JSON reader on its own?** Because it is forgiving in ways a
restore can't afford: two equal keys keep the last one, and `NaN` reads as a number. A
strict pre-check costs about two hundred lines and means every accepted file is one the
rules fully understand.

**Why is the reader's name rule stricter than the database's?** The database's unique
index folds only A to Z, and the repository adds a Kotlin `lowercase()` check for other
letters. The reader uses the repository's stricter rule, so anything it accepts also
fits the index. `BackupNameRulesTest` proves it on a real database.

**Why does a restore need an empty Match day?** An unfinished game points at specific
players. Replacing everyone underneath it would leave it pointing at people who no
longer exist, so the phone asks you to finish or discard it first.

**Why does the same data always give the same bytes?** So a golden file can be compared
line for line, and so the Python converter and the Kotlin writer can be tested against
each other. Only `exportedAt` varies.

**Can I edit the file by hand?** You can, but the reader will refuse it if the result
breaks a rule, and it says which. Nothing on the phone changes until the file passes.

**Why does an imported game say "Score not recorded"?** The web version often stored
only who won. The winner is enough for ratings, so the game counts fully; the score is
simply unknown, and you can add it on History.
