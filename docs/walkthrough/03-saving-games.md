# Walkthrough 3: saving games

This is a guided tour of milestone 3: the app now keeps its players and games on the
phone. It's written for someone who knows engineering but is new to Android. Skim
section 1 for the shape of it, then dive into whichever part you need. Section 8 answers
the questions that come up most.

It describes the code **as it is** now. Milestone 4 added the tabs, Rankings, Players
and History ([walkthrough 4](04-players-history-rankings.md)), and milestone 5 added backup, restore and the web-history
import ([walkthrough 5](05-backup-and-import.md)), which is why there are no longer gaps for those below; this
walkthrough covers what storage added. Where the code and the docs disagree, this
follows the code. Every `File.kt:line` link jumps to the line. The match-day screens
themselves are in [walkthrough 2](02-match-day.md); this one covers what storage added to them. The
Android ideas each get a short entry in [learning.md](../learning.md#milestone-3-saving-games).

---

## 1. The milestone in one page

**What it does.** The first time the app opens, it asks for the group's players and a
rough best-to-worst order, and stores them. From then on, match day works on those
stored players. Confirm saves the game as *pending*; you tally goals as they go in;
**Finalise** turns it into a *final* game, which moves everyone's rating; and the done
step shows by how much. If Android kills the app at any point, reopening it brings you
back where you were, goals and all.

**The flow.**

```
  first launch, no players stored
        │
        ▼
  FIRST RUN   "Add your players" → "Put them in rough order" → Save players ✓
        │     names best → worst → starting mu per player → players table
        ▼
  MATCH DAY   the roster comes from storage, each player rated by replaying every final game
        │     + New player → "Where do they fit?" → saved with a starting mu between neighbours
        ▼
  pick a split, or make teams manually            (walkthrough 2)
        │
        ▼
  CONFIRM     the date (today by default) → Confirm ✓
        │     one games row, status pending, pending_slot 1, plus an appearance per player
        ▼
  RECORD      "+" and "−" per player, each tap stored at once
        │     "Adjust score" for an own goal or an unknown scorer
        ▼
  Finalise result ✓   the games row becomes final (pending_slot NULL)
        │
        ▼
  DONE        the result, and each player's Skill movement → Start another match day

  app killed anywhere ──► reopened: the saved screen state brings the step back and
                          storage brings back the goals; or the roster shows
                          "Unfinished match day" with Discard and Resume →
```

Four ideas carry the whole thing:

- **Store the facts, work out the numbers.** The database holds players (with the
  starting skill they joined with) and games. Ratings are never stored: they're rebuilt
  by replaying every final game, as milestone 1's engine was designed for.
- **Every tap is a write.** A goal is stored the moment it's tapped. The screen shows
  the change at once and the database catches up a moment later, in tap order.
- **One unfinished game at a time,** and the database itself enforces it, not just the
  code.
- **Nothing is lost when Android kills the app.** The screen's position goes into a
  small bundle Android keeps for us (`SavedStateHandle`); everything else comes back
  from the database.

**How we know it's right.** When milestone 3 landed, 167 app tests ran on the laptop in
seconds (607 now, after milestones 4, 5 and 6; see [walkthrough 4](04-players-history-rankings.md#8-testing), [walkthrough 5](05-backup-and-import.md) and
[walkthrough 6](06-release.md#8-testing-and-what-was-checked-by-hand)). 92 of them drive the match-day ViewModel through whole games,
including races between taps and slow writes, and Android killing the app on every step.
20 cover first run, and 18 the result rules ported from the original web version. On a
phone or emulator, 38 instrumented tests ran the real database (131 now): the
repositories, the migration harness, first run, a whole match day from Generate to the
rating movement, and a test that resumes a stored game and recreates the activity. None
of them touches the phone's real database (section 6). As before, **every change was
reviewed adversarially by two independent AI reviewers before it was pushed**
([decisions.md](../decisions.md)).

---

## 2. The database

**What it's for:** keeping players and games on the phone, safely, in a form that can
grow with the app without ever losing a user's history.

### Room 3, KSP and the bundled SQLite

The app uses **Room**, Google's library on top of SQLite, the small database built into
every phone. You describe tables as Kotlin classes and queries as annotated functions,
and Room writes the SQL plumbing for you. This is **Room 3** (package `androidx.room3`),
the coroutine-first version ([`libs.versions.toml:18-20`](../../gradle/libs.versions.toml#L18-L20)).

Room writes that code at build time with **KSP**, Kotlin Symbol Processing: a compiler
plugin that reads annotations such as `@Entity` and `@Dao` and generates Kotlin from
them ([`libs.versions.toml:21-23`](../../gradle/libs.versions.toml#L21-L23)). The app applies both plugins
([`build.gradle.kts:13-14`](../../app/build.gradle.kts#L13-L14)), and the dependencies add Room's runtime, the SQLite driver
and Room's code generator as `ksp(...)` ([`build.gradle.kts:192-195`](../../app/build.gradle.kts#L192-L195)). *Android idea
here: see [learning.md](../learning.md#ksp-code-that-writes-code).*

The **bundled SQLite driver** ships the app's own copy of SQLite instead of using the
phone's ([`libs.versions.toml:24-26`](../../gradle/libs.versions.toml#L24-L26)). Different Android versions carry different
SQLite versions, so bundling makes every phone behave the same.
**`TeamBayesDatabase.create`** ([`TeamBayesDatabase.kt:68-73`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/TeamBayesDatabase.kt#L68-L73)) opens the database file
with that driver ([`TeamBayesDatabase.kt:70`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/TeamBayesDatabase.kt#L70)), registers the migrations, and runs
queries on `Dispatchers.IO`, the thread pool meant for waiting on disks
([`TeamBayesDatabase.kt:72`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/TeamBayesDatabase.kt#L72)).

### The three tables

**`Entities.kt`** describes the tables. *Android idea here: see [learning.md](../learning.md#room-entities-daos-and-the-database).*

| Table | Holds | Key columns |
|---|---|---|
| `players` ([`Entities.kt:21-31`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Entities.kt#L21-L31)) | One row per player | `id` (a UUID), `name` (unique), `active`, `starting_mu`, `created_at` |
| `games` ([`Entities.kt:54-77`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Entities.kt#L54-L77)) | One row per game | `played_at`, `status` (`pending` or `final`), `pending_slot`, `winner`, `score_a`/`score_b`, `selection`, `created_at`, and (since schema version 2) `source` |
| `appearances` ([`Entities.kt:85-109`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Entities.kt#L85-L109)) | Who played in which game | `game_id`, `player_id`, `team` (`a` or `b`), `goals` |

Times are epoch milliseconds, the unit the engine's `Game` already uses. `selection`
records how the teams were made (`generated`, `edited` or `manual`, or `unknown` for a
game imported from the web version, which never said), so one day the app can ask
whether the balancer's teams give closer games than hand-picked ones. `source` (`app` or
`import`) says where a game was first entered, and a final game whose two score columns
are both empty is one whose score was never recorded: only an import writes one
([walkthrough 5](05-backup-and-import.md)).

The **foreign keys** on `appearances` ([`Entities.kt:79-102`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Entities.kt#L79-L102)) protect history: deleting
a game deletes its appearances with it (a *cascade*), but a player who has appearances
can't be deleted at all. **`GameWithAppearances`** ([`Entities.kt:112-116`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Entities.kt#L112-L116)) loads a
game and its appearances together.

### Why ratings are never stored

A player row holds only `starting_mu`, the skill estimate they joined with. Their
current rating is worked out by replaying every final game in order, from everyone's
starting rating ([`Ratings.kt:21-29`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Ratings.kt#L21-L29)). So editing, deleting or back-dating a game can
never leave a stale number behind, and a migration only ever has to carry players and
games across ([`TeamBayesDatabase.kt:52`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/TeamBayesDatabase.kt#L52)). Replaying is cheap: each game is a few dozen
sums.

### The `pending_slot` trick

There must never be two unfinished games. The obvious rule, "unique where status is
pending", is a *partial index*, which Room can't declare. So `games` has an extra
column, `pending_slot`, with a unique index ([`Entities.kt:57`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Entities.kt#L57)): it's `1` while a game
is pending and `NULL` once it's final ([`Entities.kt:48-52`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Entities.kt#L48-L52)). SQLite treats every
`NULL` as different from every other, so any number of final games fit, but only one row
can hold a `1`. Finalising sets it back to `NULL` in the same statement that marks the
game final ([`Daos.kt:109-114`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Daos.kt#L109-L114)). A test inserts a second pending row behind the
repository's back and checks the database itself refuses it.

### The DAOs and transactions

A **DAO** (data access object) is an interface of queries, and Room generates its body.
**`PlayerDao`** ([`Daos.kt:10-46`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Daos.kt#L10-L46)) and **`GameDao`** ([`Daos.kt:49-130`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Daos.kt#L49-L130)) are the only
code that writes SQL. Two details matter:

- **Queries that return `Flow`** ([`Daos.kt:12-13`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Daos.kt#L12-L13), [`Daos.kt:51-57`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Daos.kt#L51-L57)) don't just
  answer once: Room re-runs them whenever a table they read changes, and the new answer
  flows to whoever is watching. That's how a new player appears on the roster by
  themselves. *Android idea here: see [learning.md](../learning.md#flow-from-a-database).*
- **Deleting is narrow on purpose.** `deletePendingGame` only deletes a game whose
  status is `pending` ([`Daos.kt:116-121`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Daos.kt#L116-L121)), so no bug can erase a finished game this
  way. Milestone 4 added a second, equally narrow query for the one deliberate case:
  deleting a *final* game from History ([`Daos.kt:128-129`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Daos.kt#L128-L129)).

Every write in the repositories runs inside **`withWriteTransaction`**: a group of
statements that happens completely or not at all. Saving a game, for example, checks
there's no pending game, checks every player exists, inserts the game and inserts its
appearances, as one unit ([`Games.kt:255-268`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L255-L268)). If anything fails half-way, nothing is
saved. *Android idea here: see [learning.md](../learning.md#transactions).*

### Exported schemas and the migration harness

**What it's for:** making sure a future version of the app can change the tables without
losing anyone's games.

Room writes each schema version as JSON into `app/schemas/`
([`build.gradle.kts:117-121`](../../app/build.gradle.kts#L117-L121)), and those files are committed. Version 1 is [`1.json`](../../app/schemas/io.github.valnrys.teambayes.data.db.TeamBayesDatabase/1.json).
The rules for changing the schema sit in the database's KDoc
([`TeamBayesDatabase.kt:36-53`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/TeamBayesDatabase.kt#L36-L53)):

1. Bump **`SCHEMA_VERSION`** ([`TeamBayesDatabase.kt:17`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/TeamBayesDatabase.kt#L17)).
2. Write a `Migration` and add it to **`ALL_MIGRATIONS`** ([`TeamBayesDatabase.kt:34`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/TeamBayesDatabase.kt#L34)),
   the one list used by both the app and the tests.
3. Build, so Room writes the new JSON, and commit it.
4. Add a migration test.

**`MigrationTest`** (4 tests) then guards every future version. It reads the exported
JSON files ([`MigrationTest.kt:57-64`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/MigrationTest.kt#L57-L64)) and checks that every version can be created,
that the versions run 1 to n with one migration per step, that the newest file matches
`SCHEMA_VERSION`, and that a pending game and a final game seeded in the *oldest* schema
survive migration to the newest ([`MigrationTest.kt:97-160`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/MigrationTest.kt#L97-L160)). Nothing there needs
editing when the schema changes.

**Schema version 2** is the first real migration. It adds the `source` column to `games`
with one `ALTER TABLE … ADD COLUMN source TEXT NOT NULL DEFAULT 'app'`
(**`MIGRATION_1_2`**, [`TeamBayesDatabase.kt:24-28`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/TeamBayesDatabase.kt#L24-L28)), so every game already on a phone
keeps its place and is marked as entered on the app, and no table is rebuilt. The
seeded-data test also plants a version-1 game with no score and the selection `unknown`,
and checks it reads back that way with its appearances intact.

**The no-destructive-migration check.** Room has an escape hatch,
`fallbackToDestructiveMigration`, which wipes the database when no migration exists. It
would silently delete every game. **`NoDestructiveMigrationTest`**
([`NoDestructiveMigrationTest.kt:13-25`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/NoDestructiveMigrationTest.kt#L13-L25)) is a plain laptop test that searches the app's
source for it and fails the build if it appears.

### Name normalisation

Two people typing "Sam  Smith" and "sam smith" mean the same player. **`normaliseName`**
([`Names.kt:18-19`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Names.kt#L18-L19)) puts every name into one form before it's stored or compared:
Unicode NFC (so an accent typed as a separate mark becomes the single accented letter),
no spaces at the ends, and any run of spaces inside turned into one. Case is kept as
typed but ignored when comparing.

The database's own uniqueness check uses SQLite's `NOCASE`, which only folds A to Z
([`Entities.kt:15-20`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Entities.kt#L15-L20)), so "Émile" and "émile" would slip past it. The repository
therefore also compares in Kotlin, inside the same transaction ([`Players.kt:172-176`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Players.kt#L172-L176)).

### `Mapping.kt`: rows to app types

The tables store short text codes. **`Mapping.kt`** turns them into Kotlin types and
back, so nothing outside the data package ever sees `'a'` or `'pending'`. An unknown
code is an error, not a guess ([`Mapping.kt:28-33`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Mapping.kt#L28-L33)). Since milestone 6 the codes for
`Selection`, `GameSource` and `Team` are spelled out in `when` tables
([`Mapping.kt:35-65`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Mapping.kt#L35-L65)) rather than taken from the constants' names, and a test pins
every string, so renaming a constant can never change what's stored ([walkthrough 6](06-release.md#4-shrinking)).
**`toPendingGame`** ([`Mapping.kt:75-87`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Mapping.kt#L75-L87)) treats the scores as an override only when
both are set ([`Mapping.kt:77`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Mapping.kt#L77)); **`toFinalGame`** ([`Mapping.kt:101-114`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Mapping.kt#L101-L114)) insists a
final game has a winner, and reads its score as present (both columns) or not recorded
(neither; half a score is an error); **`newGameRow`** ([`Mapping.kt:138-154`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Mapping.kt#L138-L154)) builds a
fresh pending row with `pending_slot` 1. These are plain functions, so laptop tests
check them.

---

## 3. The repositories

**What it's for:** one door per kind of data. Screens talk to repositories, never to the
database, so the rules live in one place and tests can swap in fakes.

### `PlayerRepository`

**`PlayerRepository`** ([`Players.kt:39-89`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Players.kt#L39-L89)) has seven members. Milestone 3 had three:
the `players` flow (everyone, alphabetical), `addPlayersInOrder` for first run, and
`addPlayer` for one player with a starting mu chosen by the caller. Milestone 4 added
`playerIdsInGames`, `renamePlayer`, `setActive` and `deletePlayer` ([walkthrough 4](04-players-history-rankings.md#3-what-the-data-layer-gained)).
**`StoredPlayer`** ([`Players.kt:26-32`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Players.kt#L26-L32)) is a player as stored.

**`RoomPlayerRepository`** ([`Players.kt:110-191`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Players.kt#L110-L191)) is the real one. Its clock and id
maker are constructor parameters, so tests can make them predictable.

- **`addPlayersInOrder`** ([`Players.kt:125-129`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Players.kt#L125-L129)) cleans the names and gives them
  evenly spaced starting mus with the engine's `Prior.fromRankOrder`, best first.
- **`addPlayer`** ([`Players.kt:131-136`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Players.kt#L131-L136)) refuses a non-finite mu and returns the new
  id.
- **`insertAll`** ([`Players.kt:169-187`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Players.kt#L169-L187)) adds the whole list in one transaction, or
  nobody: a duplicate anywhere throws **`DuplicateNameException`** ([`Players.kt:92`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Players.kt#L92))
  and nothing is saved.

### `GameRepository`

**`GameRepository`** ([`Games.kt:141-218`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L141-L218)) is the life of a game: `savePending`,
`setGoals`, `setScoreOverride`, `finalise` and `discardPending`, plus two flows,
`pendingGame` and `finalGames`. **`PendingGame`** ([`Games.kt:57-65`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L57-L65)) and
**`FinalGame`** ([`Games.kt:79-89`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L79-L89)) are what they hand out, with the engine's own
`Outcome` for the winner. Milestone 5 made a final game's score optional (it's `null`
for an imported game whose score was never recorded) and gave it a `source`; see
[walkthrough 5](05-backup-and-import.md). **`Selection`** ([`Games.kt:15-36`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L15-L36)) moved here from match day, so the
badge on the confirm step is exactly what's saved.

**`RoomGameRepository`** ([`Games.kt:226-340`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L226-L340)):

- **`savePending`** ([`Games.kt:245-269`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L245-L269)) refuses empty teams, a player listed twice
  and unknown players, and throws **`PendingGameExistsException`** if a game is already
  waiting. Everyone starts on 0 goals.
- **`setGoals`** ([`Games.kt:271-278`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L271-L278)) updates one appearance, and checks exactly one
  row changed, so a goal for someone not in the game is an error.
- **`setScoreOverride`** ([`Games.kt:280-286`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L280-L286)) stores a typed score, or clears it with
  `null`.
- **`finalise`** ([`Games.kt:288-295`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L288-L295)) stores the winner and score it's given. It
  doesn't check that the winner matches the score: deciding the winner is the screen's
  job (section 5).
- **`discardPending`** ([`Games.kt:297-302`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L297-L302)) deletes the pending game, and the cascade
  takes its appearances.

**Surprise:** `finalGames` drops repeats ([`Games.kt:238-243`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L238-L243)). Every goal tap changes
`appearances`, which re-runs the final-games query even though no final game changed.
`distinctUntilChanged` stops that from triggering a pointless replay of every rating.

### `RatingsRepository`: replaying on demand

**`RatingsRepository`** ([`Ratings.kt:30-107`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Ratings.kt#L30-L107)) works ratings out from the other two.

- **`roster`** ([`Ratings.kt:56-57`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Ratings.kt#L56-L57)) is the one flow screens should watch. It combines
  players and final games and replays once per change, on a background thread
  (`flowOn`), giving every player with their current rating. Since milestone 4 it also
  skips a moment when the two answers disagree (a game naming a player who isn't there
  yet; [walkthrough 4](04-players-history-rankings.md#players-and-games-are-two-queries-wait-until-they-agree)). **`ratings`** ([`Ratings.kt:60-61`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Ratings.kt#L60-L61)) is the same thing as a
  map.
- **`ratingChange(gameId)`** ([`Ratings.kt:91-94`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Ratings.kt#L91-L94)) gives each player's rating just
  before and just after one game, for the done step. It reads them from the replay's
  history ([`Ratings.kt:165-179`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Ratings.kt#L165-L179)), so a game entered late but dated earlier still shows
  the right movement, unaffected by games played after it.
- **`ratingsBefore`** ([`Ratings.kt:97-106`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Ratings.kt#L97-L106)) gives everyone's ratings just before a
  game. Only tests use it so far.

Milestone 4 added the standings table and a player's rating history, both by the same
replay ([walkthrough 4](04-players-history-rankings.md#3-what-the-data-layer-gained)).

The replay itself is in plain functions ([`Ratings.kt:109-179`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Ratings.kt#L109-L179)), kept apart from flows
and threads so laptop tests can check them directly.

### `Skill`: the number people see

**`skillOf`** ([`Skill.kt:14`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Skill.kt#L14)) turns a rating into the number shown on the done step:
`round((mu − 2 × sigma) × 40)`. Subtracting two sigmas makes it cautious, so a player we
know little about can't shoot up on one lucky game, and the 40 makes it read like a
skill level. A brand-new average player is about 333. The formula matches the original
web version ([`Skill.kt:6-13`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Skill.kt#L6-L13)).

### `AppContainer` and `TeamBayesApplication`: wiring without Hilt

**`AppContainer`** ([`AppContainer.kt:23-78`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppContainer.kt#L23-L78)) builds the database and the repositories
on top of it (players, games, ratings and, since milestone 5, backup), plus the one
safety copy that a restore's undo depends on (see [walkthrough 5](05-backup-and-import.md)). That's the whole
object graph: six objects. Many Android apps use a dependency-injection library such as
Hilt for this; here it would be more machinery than the problem.

**`TeamBayesApplication`** ([`TeamBayesApplication.kt:13-29`](../../app/src/main/kotlin/io/github/valnrys/teambayes/TeamBayesApplication.kt#L13-L29)) is the app's
`Application`, an object Android creates once, before any screen, and keeps for the life
of the process. It builds the container in `onCreate`. The manifest names it
([`AndroidManifest.xml:21`](../../app/src/main/AndroidManifest.xml#L21)), and **`MainActivity`** fetches the container from it
([`MainActivity.kt:19`](../../app/src/main/kotlin/io/github/valnrys/teambayes/MainActivity.kt#L19)). It's `open`, with an overridable **`createContainer`**
([`TeamBayesApplication.kt:28`](../../app/src/main/kotlin/io/github/valnrys/teambayes/TeamBayesApplication.kt#L28)), for one reason: the instrumented tests swap in an
in-memory database (section 6). *Android idea here: see [learning.md](../learning.md#the-application-class).*

**`TeamBayesApp`** ([`TeamBayesApp.kt:60-91`](../../app/src/main/kotlin/io/github/valnrys/teambayes/TeamBayesApp.kt#L60-L91)) is the top of the screen tree. The first
time it's shown it reads the stored players once: none means first run (which since
milestone 5 also offers "Restore from a backup", see [walkthrough 5](05-backup-and-import.md)), some means the
main app, **`AppShell`** with its four tabs starting on match day ([walkthrough 4](04-players-history-rankings.md#2-the-tabs);
[`TeamBayesApp.kt:66-71`](../../app/src/main/kotlin/io/github/valnrys/teambayes/TeamBayesApp.kt#L66-L71)). It doesn't keep watching, so adding a player on match day
can't flip the screen. The choice is remembered with `rememberSaveable`
([`TeamBayesApp.kt:62`](../../app/src/main/kotlin/io/github/valnrys/teambayes/TeamBayesApp.kt#L62)), so it survives rotation and process death. It is saved as
text, the constant's name (or an empty string while undecided), through a small `Saver`
([`TeamBayesApp.kt:25-38`](../../app/src/main/kotlin/io/github/valnrys/teambayes/TeamBayesApp.kt#L25-L38)), so the saved bundle never holds an enum object that the
release build's shrinker might rename ([walkthrough 6](06-release.md#4-shrinking)). While the database answers,
which takes milliseconds, nothing is drawn. There's still no navigation library: first
run, then four tabs with at most one inner page each, need only a few lines of rules
([`TeamBayesApp.kt:44-49`](../../app/src/main/kotlin/io/github/valnrys/teambayes/TeamBayesApp.kt#L44-L49)).

---

## 4. First run

**What it's for:** getting the group's players into the app with a sensible starting
point, so the first teams aren't a blind guess.

### `FirstRunViewModel.kt`

**`FirstRunUiState`** ([`FirstRunViewModel.kt:50-71`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L50-L71)) holds the step (`ADD` or `RANK`),
the names (best first, once ranked), the typed draft, a duplicate warning, and three
save fields: `saving`, `saved` and `saveProblem`. Three derived values:

- **`busy`** ([`FirstRunViewModel.kt:64`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L64)) is true from the tap on Save until the screen
  goes, so nothing flashes back to enabled while first run closes.
- **`canContinue`** needs 2 players (**`MIN_PLAYERS_TO_CONTINUE`**,
  [`FirstRunViewModel.kt:22`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L22)); **`belowMatchDayMinimum`** is true under 4
  (**`MIN_PLAYERS_FOR_MATCH_DAY`**, [`FirstRunViewModel.kt:25`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L25)), which shows a hint
  that match day needs four to generate teams.

**`FirstRunViewModel`** ([`FirstRunViewModel.kt:103-106`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L103-L106)) takes the repository and a
**`SavedStateHandle`**. Its starting state is read from that handle
([`FirstRunViewModel.kt:108-115`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L108-L115)), and the private **`change`** function
([`FirstRunViewModel.kt:121-128`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L121-L128)) sets every new state *and* writes the step, names,
draft and `saved` flag back to it. So if Android kills the app mid-typing, the names
come back. *Android idea here: see [learning.md](../learning.md#savedstatehandle-in-depth).*

The actions, all through `change`:

- **`setDraft`** ([`FirstRunViewModel.kt:130-132`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L130-L132)) caps the name at 60 characters.
  **`addPlayer`** ([`FirstRunViewModel.kt:140-149`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L140-L149)) normalises the name, ignores a
  blank one and refuses a duplicate, ignoring case. **`removePlayer`**
  ([`FirstRunViewModel.kt:152-153`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L152-L153)) takes one off.
- **`loadSamplePlayers`** ([`FirstRunViewModel.kt:159-160`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L159-L160)) fills the list with the 14
  made-up names. Only debug builds show the button (below).
- **`next`** ([`FirstRunViewModel.kt:163-165`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L163-L165)) and **`back`**
  ([`FirstRunViewModel.kt:168-170`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L168-L170)) move between the two steps; back keeps the ranking
  and is ignored while busy.
- **`move(from, to)`** ([`FirstRunViewModel.kt:177-182`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L177-L182)) is the only way the order
  changes. Dragging and TalkBack's "Move up" and "Move down" all call it.
- **`save`** ([`FirstRunViewModel.kt:194-215`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L194-L215)) stores the names best first and sets
  `saved`. **Surprise:** if storage says a name already exists *and every name* is
  already stored, an earlier save must have gone through before the app was killed, so
  that counts as success ([`FirstRunViewModel.kt:202-208`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt#L202-L208)). If only some exist, you're
  sent back to step 1 to fix the name.

### The `saved` flag

**`FirstRunRoute`** ([`FirstRunScreen.kt:32-53`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunScreen.kt#L32-L53)) builds the ViewModel through a factory
that hands it a `SavedStateHandle` ([`FirstRunScreen.kt:41-45`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunScreen.kt#L41-L45)), and moves on to match
day when the state says `saved` ([`FirstRunScreen.kt:47-51`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunScreen.kt#L47-L51)), not when a callback
fires. **Why:** if the activity is recreated while a save is running, a callback
captured by the old screen would be lost. A flag in the state, which is also in the
saved bundle, is seen by whichever screen is showing when the save lands.
`rememberUpdatedState` lets the effect call the latest `onDone` without restarting.

**`FirstRunScreen`** ([`FirstRunScreen.kt:59-76`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunScreen.kt#L59-L76)) is stateless: it draws the step and
makes the phone's back gesture go back a step on the ranking screen.

### `AddPlayersStep.kt`

**`AddPlayersStep`** ([`AddPlayersStep.kt:55-109`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/AddPlayersStep.kt#L55-L109)) is one scrolling list: a heading and
explanation, a "Restore from a backup" link for a group that already has a backup file
(added in milestone 5: [`AddPlayersStep.kt:70`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/AddPlayersStep.kt#L70); [walkthrough 5](05-backup-and-import.md)), the name field, and
the names so far, each with a remove button named "Remove Ottoline" for TalkBack
([`AddPlayersStep.kt:157-178`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/AddPlayersStep.kt#L157-L178)). **Next →** is pinned below with the hint about match
day's four-player minimum ([`AddPlayersStep.kt:93-107`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/AddPlayersStep.kt#L93-L107)). The name field has a stable
key, so it keeps focus as the list grows. The keyboard's Done adds the name, or just
closes the keyboard when the field is blank ([`AddPlayersStep.kt:137-141`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/AddPlayersStep.kt#L137-L141)).

**Debug-only sample players** ([`AddPlayersStep.kt:74-83`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/AddPlayersStep.kt#L74-L83)). "Load sample players" sits
behind `BuildConfig.DEBUG`, a constant the build sets to false for release builds
([`build.gradle.kts:169-171`](../../app/build.gradle.kts#L169-L171)). The compiler drops the whole block, so the button can't
reach a real user and fill their list with made-up people.

### `RankPlayersStep.kt`: dragging, and TalkBack

**`RankPlayersStep`** ([`RankPlayersStep.kt:63-125`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/RankPlayersStep.kt#L63-L125)) shows the names as numbered cards
to drag into order, best at the top, with Back and **Save players ✓** pinned below.

**The drag library.** Dragging comes from [Reorderable](https://github.com/Calvin-LL/Reorderable), a small Apache-2.0 library
([`libs.versions.toml:27-28`](../../gradle/libs.versions.toml#L27-L28), [`build.gradle.kts:189-190`](../../app/build.gradle.kts#L189-L190)). It reports "the item at
position 5 moved to position 3", and the screen passes that to `move`
([`RankPlayersStep.kt:70-72`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/RankPlayersStep.kt#L70-L72)). **Surprise:** the heading is also an item in the list,
so the library's positions are one more than the ranking's, which
**`ITEMS_ABOVE_PLAYERS`** ([`RankPlayersStep.kt:50`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/RankPlayersStep.kt#L50)) corrects. A long press on the
handle picks a row up ([`RankPlayersStep.kt:184-194`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/RankPlayersStep.kt#L184-L194)), so brushing past while scrolling
never moves anyone.

**TalkBack actions.** A blind user can't drag. **`RankRow`**
([`RankPlayersStep.kt:144-198`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/RankPlayersStep.kt#L144-L198)) makes each row one stop ("3. Ottoline") with two
**custom actions**, "Move up" and "Move down", found in TalkBack's actions menu
([`RankPlayersStep.kt:164-169`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/RankPlayersStep.kt#L164-L169)). They call the same `move`, so every way of reordering
behaves the same. An action is left out where it can't apply, such as "Move up" at the
top. The drag handle is hidden from TalkBack, since it would be a second stop that does
nothing a TalkBack user can use ([`RankPlayersStep.kt:189-191`](../../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/RankPlayersStep.kt#L189-L191)). While saving,
dragging, the actions and Back are all off, so the list can't change under the save.

---

## 5. Match day changes

**What it's for:** match day on real, stored players, through to a saved result. The
flow from roster to confirm is as in walkthrough 2; this section covers what's new.

### Where the roster comes from

**`MatchDayViewModel`** now takes the players, games and ratings repositories, a
`SavedStateHandle`, the balancer's dispatcher and a clock
([`MatchDayViewModel.kt:366-373`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L366-L373)). Its `init` ([`MatchDayViewModel.kt:415-475`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L415-L475)) starts
four watchers:

1. **The roster** ([`MatchDayViewModel.kt:416-443`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L416-L443)): `ratingsRepository.roster`,
   filtered to active players and sorted by name. Inactive players' names are kept
   aside, so a stored game that includes one still shows a name.
2. **The pending game** ([`MatchDayViewModel.kt:444-453`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L444-L453)), with its date in the phone's
   time zone, for the "Unfinished match day" card.
3. **The done-step follower** ([`MatchDayViewModel.kt:454-466`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L454-L466)), which keeps the result
   on the done step in line with edits made on the History tab. It arrived with
   milestone 4: see [walkthrough 4](04-players-history-rankings.md#7-match-day-changes).
4. **The saved-state mirror** ([`MatchDayViewModel.kt:467-474`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L467-L474)), covered below.

Until the players have loaded, `loading` is true and the screen draws nothing
([`MatchDayScreen.kt:161-167`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayScreen.kt#L161-L167)), for a few milliseconds, unless reading them keeps
failing, when it says "Couldn't load match day. Trying again…" instead. A flash of an
empty roster would be worse. Each new roster also re-works the meters, in case a rating
moved ([`MatchDayViewModel.kt:505-519`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L505-L519)).

### "+ New player" and the placement sheet

A new player needs a starting rating, and "average" is a poor guess for someone the
organiser knows is good. So **`addPlayer`** ([`MatchDayViewModel.kt:593-604`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L593-L604)) doesn't
save straight away. It checks the name (normalised, ignoring case, against every stored
player, inactive ones too) and opens **"Where do they fit?"**, with the newcomer in the
middle of the ranking.

**`PlacementSheet`** ([`PlacementSheet.kt:93-156`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/PlacementSheet.kt#L93-L156)) is a bottom sheet listing everyone
best first by current mu (**`ranking`**, [`MatchDayViewModel.kt:290-292`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L290-L292)), with the new
player highlighted among them. Only they move: drag the handle, or use TalkBack's "Move
up" and "Move down" ([`PlacementSheet.kt:244-271`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/PlacementSheet.kt#L244-L271)). It uses the same drag library as
first run. **Surprises:** the sheet can't be swiped down, because dragging a row down
would fight the sheet's own swipe-to-close ([`PlacementSheet.kt:121`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/PlacementSheet.kt#L121)); and while saving
it refuses to close ([`PlacementSheet.kt:105-109`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/PlacementSheet.kt#L105-L109)). After a TalkBack move, the list
scrolls to keep the new player in view, but never during a drag, when the library is
already scrolling ([`PlacementSheet.kt:176-186`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/PlacementSheet.kt#L176-L186)).

**`startingMuAt`** ([`MatchDayViewModel.kt:322-325`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L322-L325)) turns the position into a starting
mu with the engine's `Prior.insertBetween`: the midpoint of the two neighbours, or one
step beyond either end.

**`saveNewPlayer`** ([`MatchDayViewModel.kt:633-667`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L633-L667)) stores them, ticks them and stops
any balancer run. **Surprise: the optimistic "awaiting storage" insert.** Saving returns
before the players flow reports the new player. If the screen waited, the player would
be ticked but missing from the roster for a moment, and Generate or Pick manually would
meet an id with no name. So the new player goes into **`awaitingStorage`**
([`MatchDayViewModel.kt:386-394`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L386-L394)) and is shown from there at once
([`MatchDayViewModel.kt:643-649`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L643-L649)), and each roster update removes anyone storage has
now reported ([`MatchDayViewModel.kt:425`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L425)).

### The date, and why it's stored at local noon

The confirm step now shows the date, today by default. **`DateRow`**
([`ConfirmStep.kt:126-167`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/ConfirmStep.kt#L126-L167)) opens Material's date picker, limited to today and earlier
by **`UpToToday`** ([`ConfirmStep.kt:169-179`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/ConfirmStep.kt#L169-L179)): games are replayed in date order, so a
future date would count after games really played before it. **`setPlayDate`**
([`MatchDayViewModel.kt:786-790`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L786-L790)) also ignores a future day, and any change while
saving. Both use one "today", from the ViewModel's clock: the state carries it as
**`today`** ([`MatchDayViewModel.kt:260`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L260)), refreshed when you reach the confirm step
([`MatchDayViewModel.kt:775`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L775)), and the picker is built from it, so the screen and the
ViewModel can never disagree about which days are allowed, even at midnight or in a test
with a fixed clock. **Surprise:** the picker speaks in milliseconds at midnight UTC, so
the day is converted to and from that in UTC, never the phone's time zone; otherwise it
could show the day before ([`ConfirmStep.kt:182-184`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/ConfirmStep.kt#L182-L184)).

What's stored is a third moment: **local noon** on that day, from **`toPlayedAt`**
([`MatchDayViewModel.kt:327-336`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L327-L336)). Midnight would be fragile: read an hour to the west,
midnight is the previous day, and on a daylight-saving night midnight can fall in the
skipped hour. Noon is twelve hours from either edge, so the day always reads back the
same, and clock changes, which happen at night, never move it.

### Confirm saves the game

**`confirm`** ([`MatchDayViewModel.kt:804-850`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L804-L850)) saves the chosen teams as the pending
game, dated at local noon, with the badge's selection, then goes straight to the record
step, as the original does. The proposals, edits and locks are dropped; the ticks stay.
If a game is already pending, nothing is saved and a message says so, teams intact. The
save runs under the same write lock as discarding ([`MatchDayViewModel.kt:812-821`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L812-L821)), so
a discard still running can't make this save hit "a pending game already exists".

### The record step

**`Recording`** ([`MatchDayViewModel.kt:147-173`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L147-L173)) is the game being played: its id,
both teams, each player's goals, and the adjust-score fields. **`RecordStep`**
([`RecordStep.kt:72-118`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/RecordStep.kt#L72-L118)) lays it out as the original did: three result tiles, two
score boxes, "Adjust score", then a goal row per player.

**The derivation, ported from the original** ([`MatchResult.kt:7-20`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchResult.kt#L7-L20)). The organiser
never picks a winner. They tally goals; each team's score is its sum (**`sumGoals`**,
[`MatchResult.kt:34-35`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchResult.kt#L34-L35)); the winner follows from the scores (**`winnerFromScores`**,
[`MatchResult.kt:38-42`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchResult.kt#L38-L42)). **`deriveResult`** ([`MatchResult.kt:57-68`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchResult.kt#L57-L68)) puts that
together. **`canFinalise`** ([`MatchResult.kt:78-79`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchResult.kt#L78-L79)) blocks an untouched 0–0, which
would record a draw nobody played, until a goal is tallied or the score is adjusted.

**The override.** A tally can't show an own goal or a goal nobody's sure about.
**`toggleAdjustScore`** ([`MatchDayViewModel.kt:991-1002`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L991-L1002)) switches to typed scores,
filling both boxes with the tally so editing starts from the right numbers.
**`setTypedScore`** ([`MatchDayViewModel.kt:1008-1020`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L1008-L1020)) keeps only the digits 0 to 9
(other scripts' digits would pass `isDigit`), at most two of them. A blank box counts as
0 (**`scoreFromInput`**, [`MatchResult.kt:48`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchResult.kt#L48)) but stays blank on screen. The winner
then follows the typed score.

**Every tap is stored.** **`changeGoals`** ([`MatchDayViewModel.kt:977-984`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L977-L984)) updates
the screen and then calls **`store`** ([`MatchDayViewModel.kt:1220-1239`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L1220-L1239)), which queues
the write.

- **The write lock.** All record-step writes go through one `Mutex`
  ([`MatchDayViewModel.kt:399-404`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L399-L404)), so they happen one at a time in tap order: two
  quick taps on "+" store 1 then 2, never 2 then 1. Finalise, confirm, discard and
  resume use the same lock, so each waits for the writes before it.
- **Failure and re-read.** If a write fails, the screen shows a goal storage doesn't
  have. So `store` shows "Couldn't save that change" and, once the queue is empty,
  re-reads the game from storage (**`resyncRecording`**,
  [`MatchDayViewModel.kt:1242-1253`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L1242-L1253)). Waiting for an empty queue means a later tap
  isn't wiped out by a read taken before it was stored. **`showStored`**
  ([`MatchDayViewModel.kt:1255-1269`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L1255-L1269)) then puts storage's goals and score on screen, or
  closes the record step if the game has gone.

**`finalise`** ([`MatchDayViewModel.kt:1022-1082`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L1022-L1082)) doesn't trust the screen. It waits
its turn on the lock, so every earlier tap has been stored or has failed, then reads the
stored game back and compares the *whole* recording with what's on screen: every
player's goals and the adjusted score, if any (**`Recording.matches`**,
[`MatchDayViewModel.kt:163-173`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L163-L173); [`MatchDayViewModel.kt:1041-1054`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L1041-L1054)). A typed score is
compared as a number, so a blank box and "0" match. If anything differs, even where the
result would come out the same, nothing is saved: the screen is put right from storage,
they're told, and Finalise is ready again for the numbers they can now see. Otherwise it
stores the result worked out from storage, works out the movement and moves to the done
step. If the movement can't be worked out, the result is still safe and the done step
says so.

**Accessibility on the record step.** The three result tiles are one TalkBack stop with
one sentence, "Result: Bibs winning, 2–1", in a polite live region, so each goal that
changes the result is announced ([`RecordStep.kt:129-175`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/RecordStep.kt#L129-L175)). Each goal row reads
"Ottoline, 2 goals", and its 48 dp buttons are named "Add a goal for Ottoline" and
"Remove a goal from Ottoline" ([`RecordStep.kt:263-295`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/RecordStep.kt#L263-L295)). At 0 the "−" stays on screen
but disabled, so focus never jumps. Below 480 dp wide, the two teams' lists stack
instead of sitting side by side ([`RecordStep.kt:55-56`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/RecordStep.kt#L55-L56)), a documented divergence from
the original.

### The done step and movement

**`movementsFrom`** ([`MatchResult.kt:95-97`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchResult.kt#L95-L97)) turns `ratingChange` into
**`Movement`**s: Skill after minus Skill before, biggest rise first, ties by name.
**`DoneStep`** ([`DoneStep.kt:47-100`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/DoneStep.kt#L47-L100)) shows the result card and one row per player: "▲
+14" in green, "▼ −9" in red, or "0" ([`DoneStep.kt:130-167`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/DoneStep.kt#L130-L167)). TalkBack hears words,
not arrows: "Ottoline, Skill up 14". A game just finished always has a score, but a
restore (walkthrough 5) can replace it while the done step is open with an imported game
that has none; the result card then says "Score not recorded" ([`DoneStep.kt:102-124`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/DoneStep.kt#L102-L124)),
and the done step's result is the winner plus a score that may be missing. **Start
another match day** ([`MatchDayViewModel.kt:1184-1207`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L1184-L1207)) clears the ticks for a fresh
start. Since milestone 4 the original's "View full Rankings →" button ends the list and
opens the Rankings tab ([`DoneStep.kt:84`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/DoneStep.kt#L84); [walkthrough 4](04-players-history-rankings.md)).

### The unfinished-game card

While a game is pending, the roster shows **`PendingGameCard`**
([`RosterStep.kt:150-177`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/RosterStep.kt#L150-L177)): "Unfinished match day", its date, **Discard** and **Resume
→**.

- **`resumeUnfinished`** ([`MatchDayViewModel.kt:908-923`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L908-L923)) is ignored while the discard
  question is open. Otherwise it reads the pending game under the write lock, so a goal
  tapped just before Back is counted, and opens the record step with every stored goal
  and any typed score. **Divergence:** the original restarts the tally on resume,
  because it stored nothing until the end.
- **`discardUnfinished`** ([`MatchDayViewModel.kt:931-933`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L931-L933)) asks first, "Discard this
  unfinished match day?". **Divergence:** the original discards at once, but a delete
  can't be undone and the button sits beside Resume.
- **`confirmDiscardUnfinished`** ([`MatchDayViewModel.kt:946-969`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L946-L969)) hides the card and
  clears the ticks at once, then deletes in the background. Ticks made meanwhile are
  kept. When the delete lands it clears the game from the screen state straight away,
  rather than waiting for storage to report it, so the card can't flash back; if the
  delete fails, the card comes back with a message.

Back from the record step ([`MatchDayViewModel.kt:871-896`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L871-L896)) lands on the roster, where
the card offers the game again. The original had no way back from recording, but nothing
is lost: every goal is already stored.

### `SavedStateHandle`: surviving process death

A ViewModel survives rotation, but not Android killing the app in the background.
**`MatchDaySavedState.kt`** handles that ([`MatchDaySavedState.kt:8-22`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDaySavedState.kt#L8-L22)).

- **`SavedMatchDay`** ([`MatchDaySavedState.kt:40-55`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDaySavedState.kt#L40-L55)) is the part of the state worth
  keeping: the step, ticks, proposals (ids only), locks, the working copy, the confirm
  step's teams and date, the search and new-player text, the record step's adjusted
  score (whether it's on and the typed boxes), and which game the record or done step
  was showing. Ratings, stored players' names and goals are left out: they come back
  from storage, so they can't go stale, and the bundle stays small.
- **`writeTo`** ([`MatchDaySavedState.kt:57-83`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDaySavedState.kt#L57-L83)) and **`readFrom`**
  ([`MatchDaySavedState.kt:87-113`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDaySavedState.kt#L87-L113)) store each part under its own key, because a
  `Bundle` holds only simple types. A date goes in as its day number.
- **The mirror** ([`MatchDayViewModel.kt:467-474`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L467-L474)) writes the state on every change,
  but only once loading has finished, so the empty starting state never overwrites a
  match day waiting to be restored.
- **`restore`** ([`MatchDaySavedState.kt:172-213`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDaySavedState.kt#L172-L213)) rebuilds the screen once players
  have loaded, re-working every meter from today's ratings. It checks first: if the
  saved teams mention someone who has gone, or a step is missing what it needs (a
  confirm step without the board Back returns to), you land on the roster with your
  ticks rather than a crash ([`MatchDaySavedState.kt:186-201`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDaySavedState.kt#L186-L201)).
- **The record and done steps** need their game read back first, so `init` does that
  before showing anything (**`readResultStep`**, [`MatchDayViewModel.kt:536-554`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L536-L554)). If
  the game has gone, finalised or discarded elsewhere, you land on the roster.

*Android idea here: see [learning.md](../learning.md#savedstatehandle-in-depth) and [learning.md](../learning.md#remembersaveable).*

---

## 6. Testing

**What it's for:** proving storage keeps what it should, and that no test can ever touch
a real user's data.

### On the laptop: fakes with gates

**`InMemoryRepositories.kt`** holds fake repositories that keep everything in memory and
follow the real rules match day relies on: unique names, one pending game
([`InMemoryRepositories.kt:38-40`](../../app/src/test/kotlin/io/github/valnrys/teambayes/fakes/InMemoryRepositories.kt#L38-L40)). They also record what they were asked to do, and
they have **gates**: `CompletableDeferred` values that make a write wait until the test
opens them ([`InMemoryRepositories.kt:159-199`](../../app/src/test/kotlin/io/github/valnrys/teambayes/fakes/InMemoryRepositories.kt#L159-L199)), plus switches that make a write fail.
That lets a test act *while* a save is still running, which is exactly where race bugs
live. Some of the race tests:

- `backThenResume_whileAGoalIsBeingStored_showsTheStoredCount`: tap a goal, go Back and
  Resume while it's still being written, and the resumed screen shows the stored count.
- `discard_hidesTheCardAtOnceAndKeepsTicksMadeMeanwhile`: ticks made during a slow
  delete survive it.
- `confirm_waitsForADiscardStillRunning`: Confirm during a slow discard waits for it,
  rather than failing with "already a pending game".
- `finalise_refusesWhenStorageDiffersFromTheScreen_thenSavesWhatsStoredOnTheNextTap`,
  and `finalise_whileAdjusted_refusesIfAStoredGoalDiffersEvenThoughTheResultMatches`: a
  failed goal write under a typed score leaves the result the same, but Finalise still
  refuses.

**Process death on the laptop.** The `processDeath_…` tests build a second ViewModel
from the *same* `SavedStateHandle` and repositories as the first, which is what Android
does after killing the app. Each step is covered, including the record step coming back
with every goal and a cleared score box still blank.

### On a phone: the in-memory test runner

Instrumented tests run inside a real app on a device. Without care, they'd run against
the phone's real database: a test that discards "any pending game" would delete the
organiser's real one.

**`TeamBayesTestRunner`** ([`TeamBayesTestRunner.kt:33-36`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/TeamBayesTestRunner.kt#L33-L36)) prevents that. It's
registered as the test runner in the build ([`build.gradle.kts:133-135`](../../app/build.gradle.kts#L133-L135)) and starts the
app with **`TestTeamBayesApplication`** ([`TeamBayesTestRunner.kt:39-50`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/TeamBayesTestRunner.kt#L39-L50)) instead of
the real one. That subclass overrides `createContainer` to build an in-memory database,
which exists only while the tests run. **`resetContainer`**
([`TeamBayesTestRunner.kt:46-49`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/TeamBayesTestRunner.kt#L46-L49)) swaps in a fresh, empty one, so tests that launch the
real activity start clean. The other tests never go through the app's container: the
match-day screen tests build their own with **`inMemoryContainer`**
([`TestContainers.kt:17-24`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/TestContainers.kt#L17-L24)), `FirstRunScreenTest` uses a fake repository, the
repository tests use `DatabaseTest` (below), and `MigrationTest` works on a throwaway
file of its own, `migration-test.db`, deleted before each test. The runner's KDoc lists
how each kind of test gets its data ([`TeamBayesTestRunner.kt:14-21`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/TeamBayesTestRunner.kt#L14-L21)). The production
app carries no test switch; it only lets a subclass build the container. *Android idea
here: see [learning.md](../learning.md#a-custom-test-runner).*

The repository tests share **`DatabaseTest`** ([`DatabaseTestSupport.kt:15-41`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/DatabaseTestSupport.kt#L15-L41)), which
opens a fresh in-memory database before each test with a predictable clock and ids, and
closes it after. **`GameRepositoryTest`** (11 tests when milestone 3 landed; 22 now)
includes `theSchemaAlsoRefusesASecondPendingGame`, which goes behind the repository to
check the `pending_slot` index itself.

**`ResumeMatchDayTest`** ([`ResumeMatchDayTest.kt:40-102`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/ResumeMatchDayTest.kt#L40-L102)) launches the real activity
with a pending game in storage, resumes it from the card, adds a goal, recreates the
activity, and checks every goal is there, on screen and in storage. **Note:**
`recreate()` is a configuration change, like a rotation, so the ViewModel survives it
([`ResumeMatchDayTest.kt:31-34`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/ResumeMatchDayTest.kt#L31-L34)). Real process death is covered by the laptop tests
above. **`AppStartTest`** ([`AppStartTest.kt:37-61`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/AppStartTest.kt#L37-L61)) runs first run into match day;
**`MatchDayScreenTest`** (7 tests) ends with a whole match day, from Generate to the
rating movement.

### Why `leaveApksInstalledAfterRun` matters

By default, `connectedDebugAndroidTest` uninstalls the app when it finishes, and
**uninstalling deletes everything the app has stored**: on a phone in real use, every
player and every game. `android.injected.androidTest.leaveApksInstalledAfterRun=true`
([`gradle.properties:5-10`](../../gradle.properties#L5-L10)) keeps it installed.

### The emulator, not your phone

The in-memory runner and the setting above are two layers of protection, not permission.
Installing the debug build over the real app, or a future test that slips past both,
could still cost real data ([`TeamBayesTestRunner.kt:26-28`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/TeamBayesTestRunner.kt#L26-L28)). **Run instrumented tests
on an emulator or a spare phone, never on the phone that holds the group's games.** The
timing test's limit still only applies on a physical phone (walkthrough 2).

---

## 7. Known gaps

- **Players, History and Rankings arrived in milestone 4.** Renaming, deactivating and
  deleting players, editing and deleting final games, and the Rankings screen are
  covered, with their own gaps, in [walkthrough 4](04-players-history-rankings.md#9-known-gaps).
- **Backup arrived in milestone 5.** Phone backup is still off on purpose, so the games
  live only on this phone unless the organiser saves a backup file. Uninstalling the app
  deletes them. Saving and restoring a file, and bringing the web version's history
  across, are in [walkthrough 5](05-backup-and-import.md).
- **The replay grows with history.** Every change replays every final game. That's
  milliseconds for years of weekly games, but it isn't free.
- **Releases arrived in milestone 6.** Signing, R8 shrinking and the guard on the test
  APK are in [walkthrough 6](06-release.md), and the owner's checklist is [docs/release.md](../release.md).

---

## 8. Questions you might ask

**Why not store ratings? Wouldn't that be faster?** Slightly. But a stored rating can
drift out of step with the games it came from, and every fix to an old game would need
every later rating recomputed by hand. Replaying makes the games the only truth, and a
replay is a few dozen sums per game.

**Why Room rather than a simple file?** Games, players and appearances are related
records that must stay consistent: one pending game, no orphaned appearances,
all-or-nothing saves. That's what a database is for. Room adds compile-time checks of
every query, flows that update the screen, and a tested path for future schema changes.

**What happens if the phone dies mid-game?** Every goal was stored the moment it was
tapped. Reopen the app and you're back on the record step, or the roster shows the
unfinished game with Resume →.

**Why noon?** A day stored as midnight can read back as the previous day in a time zone
to the west, or fall into a skipped daylight-saving hour. Noon is twelve hours from both
edges.

**Why can't I just pick the winner?** Because a tapped tally and a separately chosen
winner can disagree, and on a dark pitch they will. The winner always follows the score.
For own goals, adjust the score. (The one exception is a game imported without a score:
History lets you choose its winner, see [walkthrough 4](04-players-history-rankings.md#6-history).)

**Why does Resume keep the goals when the original web version doesn't?** The original
stored nothing until the end, so it had nothing to resume. Here each goal is already
stored, and throwing them away would be the surprise.

**Why no Hilt or other dependency-injection library?** There are six objects to wire.
`AppContainer` does it in a handful of lines, and the ViewModel factories are a few
more. A library would add a code generator and new concepts for no gain yet.

**Can I run the tests on my phone?** Please don't, if it holds real games. The tests use
an in-memory database and the app isn't uninstalled afterwards, but an emulator costs
nothing and risks nothing.
