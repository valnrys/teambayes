# Walkthrough 4: players, history and rankings

This is a guided tour of milestone 4: the app now has four tabs, and three new screens
for looking at the group's results and tidying them up. It's written for someone who
knows engineering but is new to Android. Skim section 1 for the shape of it, then dive
into whichever part you need. Section 10 answers the questions that come up most.

It describes the code **as it is** at the end of milestone 4. Where the code and the
docs disagree, this follows the code. Every `File.kt:line` link jumps to the line.
Storage, first run and the match-day record step are in [walkthrough 3](03-saving-games.md); the match-day
screens are in [walkthrough 2](02-match-day.md). The Android ideas each get a short entry in
[learning.md](../learning.md#milestone-4-players-history-and-rankings).

---

## 1. The milestone in one page

**What it does.** After first run the app is no longer one screen. A bar along the
bottom has four tabs: **Match day**, **Rankings**, **Players** and **History**, in the
original web version's order. Rankings ranks everyone by Skill, with wins, draws,
losses, goals and recent form. Players lets the organiser rename, deactivate and delete
players, add new ones, and open a page per player with a chart of their Skill over time.
History lists every finished game, newest first, and lets the organiser fix one (the
day, who played, the goals, the score) or delete it. The original web version could do
none of the last three.

**The flow.**

```
  ┌────────────┬────────────┬────────────┬────────────┐
  │ Match day  │  Rankings  │  Players   │  History   │   the bottom bar
  └─────┬──────┴─────┬──────┴─────┬──────┴─────┬──────┘
        │            │            │            │
   (walkthrough 2,   │       list ─┴─► one player's page ◄── tap a name / row
    3) "View full    │       + rename, deactivate, delete,    from Rankings
    Rankings →" ─────┘         add ("Where do they fit?")      or History
                                                                  │
                                                  cards ──► edit a game ──► Save / Delete game
                                                                  │
   replay every final game ───────────► Rankings, the chart, the done step's movement
                                        (all three follow an edit or a delete at once)

  Back: from any tab but Match day → Match day.  From a player's page → the tab that opened it.
```

Five ideas carry the whole thing:

- **Tabs without a navigation library.** One saved value says which tab shows. A small
  class, `AppNavigation`, holds the few rules between tabs. Each tab's ViewModel belongs
  to the activity, so a half-typed name is still there when you come back.
- **Everything follows the games.** Ratings are still never stored. Edit or delete a
  game and the next replay changes every rating, every Rankings row and every chart
  point after it. Nothing has to be told.
- **Deleting is for typos only.** A player who has played can be deactivated but never
  deleted, because deleting them would silently rewrite everyone else's ratings. A game,
  though, can be edited or deleted: that's the point of History.
- **Screens watch storage and keep watching.** One failed read no longer leaves a tab
  dead until the app restarts, and while reads keep failing the screen says so rather
  than claiming there are no players or games.
- **Messages are shown once.** Each snackbar message gets its own id, so it doesn't pop
  up again when you come back to a tab.

**How we know it's right.** On the laptop, 179 new tests run in seconds (section 8): the
app now has 346 laptop tests, up from 167. They cover the tab rules, standings and form,
the game-edit rules, each screen's ViewModel (46 for Players alone, with races between
taps and slow writes), the History edit rules, the phone clock, and match day letting go
of a player who leaves the roster or following a game edited on History. On a phone or
emulator, 46 new instrumented tests run the real database and tap through the real
screens: 84 in all, up from 38 (one skipped in the last run). The engine's 87 tests are
unchanged. As before, **every change was reviewed adversarially by two independent AI
reviewers before it was pushed** ([decisions.md](../decisions.md)).

---

## 2. The tabs

**What it's for:** moving between four screens without losing your place in any of them.

### `AppShell.kt`: the bar and the tab

**`Tab`** ([`AppShell.kt:37-42`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L37-L42)) is an enum of the four tabs, each with a label and an
icon. The icons are small vector drawables drawn for the app (a ball, podium bars, two
people, a clock) rather than a library of icons, which would be a new dependency for
four shapes ([decisions.md](../decisions.md)). **`AppNavigationBar`** ([`AppShell.kt:227-240`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L227-L240)) draws
Material 3's bottom bar from that list. The icons have no description because they're
decoration; TalkBack reads each item's label and whether it's selected.

**`AppShell`** ([`AppShell.kt:177-220`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L177-L220)) is the screen after first run. It shows one tab
at a time above the bar. *Android ideas here: see [learning.md](../learning.md#saveablestateholder-for-tabs), [learning.md](../learning.md#activity-scoped-viewmodels) and
[learning.md](../learning.md#insets-under-a-bottom-bar).*

- **Each tab keeps its remembered state.** Compose forgets a screen's `remember` values
  when it leaves the screen. **`rememberSaveableStateHolder`** ([`AppShell.kt:182`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L182)) is
  a shelf where each tab's values are put away as it leaves and handed back when it
  returns; `SaveableStateProvider(tab.name)` ([`AppShell.kt:199`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L199)) is the tab's slot on
  that shelf. A scroll position survives a trip to another tab, and it survives rotation
  too.
- **Each tab's ViewModel belongs to the activity.** The Route functions ask for their
  ViewModel with plain `viewModel(...)`, and from inside the activity that means the
  activity's own, which lives as long as the activity does, whichever tab is showing.
  That's where a half-typed name or an edit in progress lives while you look at another
  tab.
- **The bar handles the bottom inset, the tab handles the rest.** The content is padded
  above the bar and told that space is used up ([`AppShell.kt:192-197`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L192-L197)), so each
  screen's own `Scaffold(contentWindowInsets = WindowInsets.safeDrawing)` adds only the
  status bar and the keyboard's excess. Match day's pinned footers therefore sit just
  above the bar.
- **The bar hides while the keyboard is open** ([`AppShell.kt:187`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L187)), like match day's
  footers, so typing never squeezes a screen to a sliver.

### `AppNavigation`: the few rules between tabs

**`AppNavigation`** ([`AppShell.kt:65-151`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L65-L151)) is a plain class holding Compose state:
which tab is showing, the one request that crosses tabs ("open this player's page"),
which tab a player's page was opened from, and a "show the list" request. Because it's
plain, the laptop can test it. *Android idea here: see [learning.md](../learning.md#tabs-without-a-navigation-library).*

- **`selectTab`** ([`AppShell.kt:104-112`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L104-L112)) is a tap on the bar. It forgets any tab to
  return to, because the organiser chose where to go. Tapping Players while already on
  Players also asks the list to show, closing any player's page, as tapping the current
  tab does in most apps. Any tap on the bar also drops a request that was never acted on
  (an "open this player" from a moment ago, say), so it can't open a page later on some
  unrelated tap of Players.
- **`openPlayer`** ([`AppShell.kt:120-125`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L120-L125)) is called from Rankings or History. It
  remembers the tab it came from and switches to Players with a request set.
- **`leftPlayerDetail`** ([`AppShell.kt:133-137`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L133-L137)) is called by Players when a page
  closes, and goes back to the remembered tab. So back from a player opened on Rankings
  lands on Rankings, as the browser's back does in the original. The page's back button
  is even labelled "← Rankings" to say so.
- **`back`** ([`AppShell.kt:140`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L140)) is the back gesture on any tab but Match day: go to
  Match day.

**Surviving rotation and process death.** **`AppNavigation.Saver`**
([`AppShell.kt:143-149`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L143-L149)) writes the four values as strings, and `rememberAppNavigation`
([`AppShell.kt:155`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L155)) uses it, so the tab you were on, and a pending "open this player",
come back after Android kills the app. *Android idea here: see [learning.md](../learning.md#listsaver).*

### Who handles the back gesture

Android gives the back gesture to the **most recently registered** `BackHandler` that's
enabled. `AppShell` registers its own ([`AppShell.kt:178-180`](../../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt#L178-L180)) before drawing any tab,
so it's the oldest; a tab's handler is newer and wins. That is the whole ordering trick:

1. On a player's page, Players' handler closes the page ([`PlayersRoute.kt:99`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersRoute.kt#L99)).
2. On the Players list with a rename open, it cancels the rename rather than leaving the
   tab with the field left behind ([`PlayersRoute.kt:100`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersRoute.kt#L100)).
3. On History's edit page, History's handler asks "Discard your edits?"
   ([`HistoryRoute.kt:160`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryRoute.kt#L160)).
4. On a match-day step, match day's handler goes back one step.
5. Otherwise the shell's handler takes you to Match day, and from Match day the app
   closes.

*Android idea here: see [learning.md](../learning.md#backhandler-order).* A tab that isn't showing isn't composed, so its
handler isn't registered: that's why no tab can steal back from another.

### `TeamBayesApp.kt`: first run or tabs

**`TeamBayesApp`** ([`TeamBayesApp.kt:42-58`](../../app/src/main/kotlin/io/github/valnrys/teambayes/TeamBayesApp.kt#L42-L58)) still chooses between first run and the
main app. It reads the stored players **once** ([`TeamBayesApp.kt:46`](../../app/src/main/kotlin/io/github/valnrys/teambayes/TeamBayesApp.kt#L46)) and remembers
the answer. It doesn't keep watching them, so deleting every player on the Players tab
can't throw the app back to first run under your feet. It shows `AppShell`
([`TeamBayesApp.kt:55`](../../app/src/main/kotlin/io/github/valnrys/teambayes/TeamBayesApp.kt#L55)) for the main app.

---

## 3. What the data layer gained

**What it's for:** letting a screen correct the past safely. The new abilities sit
behind the same repositories as before; ratings stay a replay.

### Players: rename, deactivate, delete

`PlayerRepository` ([`Players.kt:39-89`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Players.kt#L39-L89)) gained three writes and one flow:

- **`renamePlayer`** ([`Players.kt:138-148`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Players.kt#L138-L148)) cleans the name the way adding does
  (`normaliseName`), then refuses a name another player already has. It compares in
  Kotlin with `lowercase()`, because SQLite's case-insensitive index only folds A to Z,
  so "Émile" and "émile" would otherwise both fit. Inactive players count. A player
  *can* be renamed to their own name in another case ("ottoline" to "Ottoline"); the
  same name exactly does nothing.
- **`setActive`** ([`Players.kt:150-154`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Players.kt#L150-L154)) hides a player from the match-day roster or
  brings them back. Their games and rating are untouched: this is how someone leaves the
  group.
- **`deletePlayer`** ([`Players.kt:156-163`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Players.kt#L156-L163)) deletes only someone in no game at all,
  pending or final, and otherwise throws `PlayerHasGamesException`. The database's
  foreign key would refuse anyway, but with a raw constraint error; the check first
  gives the screen a clear reason.
- **`playerIdsInGames`** ([`Players.kt:121-123`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Players.kt#L121-L123)) is a flow of everyone who appears in
  any game. The Players screen uses it to offer the bin only where it will work. Every
  goal tap rewrites `appearances`, so it passes on only real changes
  (`distinctUntilChanged`).

Each one runs in a single transaction, and each throws a named exception for the cases a
screen can explain: `DuplicateNameException`, `NoSuchPlayerException`,
`PlayerHasGamesException` ([`Players.kt:92-102`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Players.kt#L92-L102)).

### Games: edit and delete a finished game

`GameRepository` ([`Games.kt:123-199`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L123-L199)) gained two writes:

- **`updateFinalGame`** ([`Games.kt:287-308`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L287-L308)) replaces a final game's day, line-ups,
  goals, score and winner from a **`FinalGameEdit`** ([`Games.kt:95-103`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L95-L103)). It keeps the
  game's id and entry time, so among games on the same day the edited one keeps its
  place in replay order. It checks the same rules as saving a new game
  ([`Games.kt:324-330`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L324-L330): a team can't be empty, nobody twice, no negative goals) and
  refuses unknown players. The row count from the update is checked too, so a game that
  vanished between the check and the write throws `NoSuchGameException` rather than
  being silently "saved" ([`Games.kt:287-308`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L287-L308)). The simplest correct way to change who
  played is to delete the game's appearances and insert the new ones, inside the one
  transaction ([`Games.kt:302-306`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L302-L306)).
- **`deleteFinalGame`** ([`Games.kt:310-315`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L310-L315)) deletes the game; its appearances go with
  it by the foreign key's cascade.

Both use DAO queries that only touch a game whose status is `final` ([`Daos.kt:66-70`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Daos.kt#L66-L70),
[`Daos.kt:107-108`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Daos.kt#L107-L108)). That mirrors the milestone 3 rule that discarding only touches a
pending game: a mistake in one path can't erase the other kind. The pending game can't
be edited or deleted this way; Discard is still its only way out.

**`selectionAfterEdit`** ([`Games.kt:337-341`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt#L337-L341)) keeps the record of how teams were made
honest. A game the balancer picked (`GENERATED`) whose line-ups change becomes `EDITED`,
so it no longer claims to be the balancer's split. Changing only goals, the score, the
winner or the date doesn't count as changing the line-ups. Tests:
[`GameEditRulesTest.kt:31`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/GameEditRulesTest.kt#L31).

### Ratings: standings and history by replay

`RatingsRepository` ([`Ratings.kt:30-112`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Ratings.kt#L30-L112)) now offers two more flows beside `roster`:

- **`standings`** ([`Ratings.kt:69-70`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Ratings.kt#L69-L70)): one line per player for the Rankings table.
- **`ratingHistory(playerId)`** ([`Ratings.kt:78-79`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Ratings.kt#L78-L79)): that player's rating after each
  of their games, for the chart. It's `null` if the player doesn't exist, for example
  once deleted.

Both come from pure functions in **`Standings.kt`**, kept away from flows and threads so
plain tests can check them.

- **`standingsOf`** ([`Standings.kt:92-143`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Standings.kt#L92-L143)) replays once for the ratings, then walks
  the games in replay order ([`Standings.kt:83`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Standings.kt#L83): played time, then entry time, then id)
  tallying each player's wins, draws, losses and goals. **Form** is the last five
  results, **oldest first**, so the newest sits on the right ([`Standings.kt:19`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Standings.kt#L19),
  [`Standings.kt:136`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Standings.kt#L136)). Players are ordered by Skill, ties by name ignoring case, then
  id, so the order never jumps about ([`Standings.kt:138-142`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Standings.kt#L138-L142)). Everyone is included,
  inactive players and players with no games too; each screen chooses whom to show.
- **`PlayerStanding`** ([`Standings.kt:37-53`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Standings.kt#L37-L53)) says a player is **provisional** until
  they've played three final games ([`Standings.kt:16`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Standings.kt#L16)), as the original web version
  does. Goals count only goals recorded against a name: a typed score that differs from
  the goal tally (an own goal) credits nobody.
- **`ratingHistoryOf`** ([`Standings.kt:151-164`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Standings.kt#L151-L164)) reads the engine's replay history, so
  the last point always equals the current rating.

### Players and games are two queries: wait until they agree

This is the subtlest piece of the milestone. Ratings are replayed from two separate
database queries, players and final games, and Room re-runs each one when *its* tables
change. So for a moment one can run ahead of the other. Take someone out of their last
game and then delete them: the new player list (without them) can meet the old game list
(which still names them). Replaying that would fail, because a game names a player who
isn't there.

**`snapshots`** ([`Ratings.kt:47-48`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Ratings.kt#L47-L48)) is the fix. It `combine`s the two flows into
pairs, then **filters** out any pair where a game names an unknown player
(**`gamesFitPlayers`**, [`Ratings.kt:120-123`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Ratings.kt#L120-L123)). The pair that doesn't fit is skipped,
and the matching one arrives a moment later when the other query catches up. The
database's foreign keys guarantee the two always agree in the end. Every replay-based
flow (`roster`, `standings`, `ratingHistory`, and the done step's `ratingChange`) starts
from `snapshots`. The alternative, reading both tables in one transaction, would need a
hand-written flow. *Android idea here: see [learning.md](../learning.md#combine-and-flow-consistency).* Tests:
[`RatingsSkewTest.kt:32`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/RatingsSkewTest.kt#L32) (the fit check) and [`RatingsSkewTest.kt:40`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/RatingsSkewTest.kt#L40) (the deleted
player is skipped, not replayed).

### `keepWatching`: don't stop after one bad read

A ViewModel watches storage for as long as the app runs. Before, one failed read ended
the collection and the screen stayed on its error, or its old data, until the app
restarted. **`keepWatching`** ([`KeepWatching.kt:39-50`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/KeepWatching.kt#L39-L50)) wraps a flow so that after a
failure it tells the screen (`onFailure` gets the cause and how many tries have failed
in a row), waits, and collects again. The wait starts at one second and doubles up to 30
seconds ([`KeepWatching.kt:12-15`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/KeepWatching.kt#L12-L15), [`KeepWatching.kt:21-22`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/KeepWatching.kt#L21-L22)); the doubling is one
small function, `retryDelayMs`, which match day's done step uses too. A good value
resets the count. Cancellation is never retried. All four tabs use it, including match
day's start-up read of a game restored after the app was closed.

**The failure is shown on the screen, not in a snackbar.** A message that goes away
would leave "No players found." or "No finalised games yet." sitting there, which
wrongly says the data has gone. So each screen's state has a `failed` flag, set by the
`onFailure` callback and cleared by the next good read, and the screen shows "Couldn't
load… Trying again…" in place of the empty message until a read works. Tests:
[`RankingsViewModelTest.kt:80`](../../app/src/test/kotlin/io/github/valnrys/teambayes/rankings/RankingsViewModelTest.kt#L80) for Rankings and [`HistoryViewModelTest.kt:537`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/HistoryViewModelTest.kt#L537) for
History. *Android idea here: see [learning.md](../learning.md#retrying-a-flow-with-retrywhen).*

### `Notice.kt`: messages that show once

A snackbar message used to be a string resource held in the ViewModel's state. The same
message twice in a row ("Couldn't save that change") looked like no change at all, so
the second never showed; and a message still held when you left the tab showed again
when you came back. **`Notice`** ([`Notice.kt:26-32`](../../app/src/main/kotlin/io/github/valnrys/teambayes/ui/Notice.kt#L26-L32)) fixes both: every notice gets its
own **id**. **`NoticeEffect`** ([`Notice.kt:55-79`](../../app/src/main/kotlin/io/github/valnrys/teambayes/ui/Notice.kt#L55-L79)) shows it, then reports it shown
**in a `finally`** ([`Notice.kt:75-77`](../../app/src/main/kotlin/io/github/valnrys/teambayes/ui/Notice.kt#L75-L77)), so it counts as shown however it ends: timed
out, swiped, or cancelled because you switched tab. The ViewModel clears only the notice
with that id, so a newer one isn't wiped by an older one finishing. **Rotation is the
one exception.** Turning the phone disposes the effect too, but the same screen comes
straight back, so the notice is kept and shown again from the start; otherwise "Ottoline
deactivated · Undo" would lose its Undo on a turn of the phone. The effect asks the
activity whether it is changing configuration ([`Notice.kt:75-77`](../../app/src/main/kotlin/io/github/valnrys/teambayes/ui/Notice.kt#L75-L77)). A notice can carry
an action: "Ottoline deactivated" has **Undo**. History uses the same notices and effect
as every other tab. *Android idea here: see [learning.md](../learning.md#one-off-messages-and-snackbars).*

### `PhoneClock`: a clock that follows the phone's time zone

`Clock.systemDefaultZone()` reads the time zone once, when it's made. A ViewModel lives
as long as the app, so a clock made that way keeps the zone the app started in: fly to
another time zone with the app open and "today" and every game's day would be worked out
in the old one. **`PhoneClock`** ([`PhoneClock.kt:17-26`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/PhoneClock.kt#L17-L26)) is a `Clock` that asks the
phone for its zone on every use. Match day and History use it by default; tests pass a
fixed clock instead ([`PhoneClockTest.kt:19`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/PhoneClockTest.kt#L19)). *Android idea here: see [learning.md](../learning.md#a-clock-that-follows-the-phones-zone).*

---

## 4. Rankings

**What it's for:** who is best, at a glance. Read-only: nothing to save.

- **`RankingsViewModel`** ([`RankingsViewModel.kt:56-76`](../../app/src/main/kotlin/io/github/valnrys/teambayes/rankings/RankingsViewModel.kt#L56-L76)) watches `standings` with
  `keepWatching`. A failed read sets `failed` and keeps what was on screen; the screen
  shows "Couldn't load…" at the top until the next good read clears it
  ([`RankingsViewModel.kt:66`](../../app/src/main/kotlin/io/github/valnrys/teambayes/rankings/RankingsViewModel.kt#L66)).
- **`rankingsStateOf`** ([`RankingsViewModel.kt:45-53`](../../app/src/main/kotlin/io/github/valnrys/teambayes/rankings/RankingsViewModel.kt#L45-L53)) drops anyone with no final
  games (active or not, as the web version does), then splits the rest with `partition`
  into **ranked** (three or more games, numbered from 1) and **provisional** (fewer).
  Order is kept in both lists. An inactive player with games is still listed.
- **`RankingsScreen`** ([`RankingsScreen.kt:79-122`](../../app/src/main/kotlin/io/github/valnrys/teambayes/rankings/RankingsScreen.kt#L79-L122)) is a `LazyColumn`: the heading, a
  one-line key to the form marks, the ranked players, then a "Provisional" shelf
  ("unranked until 3 games (n/3)"). The empty message ("No ranked players yet…") waits
  for loading to finish, and stays away while a read has failed, so it never claims
  nobody has played ([`RankingsScreen.kt:100-103`](../../app/src/main/kotlin/io/github/valnrys/teambayes/rankings/RankingsScreen.kt#L100-L103)).

**A deliberate change from the web version.** The web table has seven columns and
scrolls sideways under 520 pixels. On a phone that hides columns, and at large font
sizes even the visible ones collide. So each player is a **card**
([`RankingsScreen.kt:126-185`](../../app/src/main/kotlin/io/github/valnrys/teambayes/rankings/RankingsScreen.kt#L126-L185)): rank, name and Skill on the top line, then W-D-L,
Goals, GP and Form in a row that wraps, each with its own small label. Nothing scrolls
sideways, and a long name can wrap. The rank column is measured once for "99" at the
current text size ([`RankingsScreen.kt:79-122`](../../app/src/main/kotlin/io/github/valnrys/teambayes/rankings/RankingsScreen.kt#L79-L122)), so names line up once ranks reach 10.

**Form is never colour alone.** A win is a filled green circle, a draw a filled amber
square and a loss an empty red ring ([`RankingsScreen.kt:250-273`](../../app/src/main/kotlin/io/github/valnrys/teambayes/rankings/RankingsScreen.kt#L250-L273)), drawn with
Compose's `Canvas`, so the strip reads in greyscale. A one-line key
([`RankingsScreen.kt:282-301`](../../app/src/main/kotlin/io/github/valnrys/teambayes/rankings/RankingsScreen.kt#L282-L301)) says which is which. *Android idea here: see
[learning.md](../learning.md#drawing-with-canvas).*

**TalkBack hears a sentence, not a table.** Each card is one button that speaks a
sentence such as "Rank 3. Ottoline. Skill 351. Won 4, drawn 1, lost 2. Goals 12. Games
played 7. Form, oldest first: win, draw, loss" and whose action is labelled "Open
player" ([`RankingsScreen.kt:134-147`](../../app/src/main/kotlin/io/github/valnrys/teambayes/rankings/RankingsScreen.kt#L134-L147)). `clearAndSetSemantics` replaces everything
inside it with that one description, so the marks, labels and numbers aren't read twice.
The provisional shelf is quieter, but uses a flatter background and smaller text rather
than the web version's faded opacity, which fails contrast rules
([`RankingsScreen.kt:203-204`](../../app/src/main/kotlin/io/github/valnrys/teambayes/rankings/RankingsScreen.kt#L203-L204)). *Android idea here: see [learning.md](../learning.md#semantics-for-a-chart-and-a-card).*

Tapping a card calls `onOpenPlayer`, which the shell turns into
`AppNavigation.openPlayer`.

---

## 5. Players

**What it's for:** keeping the list of people tidy, and a page per player.

### `PlayersViewModel`

**`PlayersViewModel`** ([`PlayersViewModel.kt:181-537`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt#L181-L537)) runs the tab. It combines four
flows into one state ([`PlayersViewModel.kt:204-220`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt#L204-L220)): the players, who is in any game,
the roster with current ratings (for "Where do they fit?"), and the **open player's
record**. That last one comes from `flatMapLatest` ([`PlayersViewModel.kt:195-203`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt#L195-L203)):
whenever the open player changes, the old watch is dropped and a new one starts for the
new player. *Android idea here: see [learning.md](../learning.md#flatmaplatest).* The whole combination sits inside
`keepWatching`, so it survives a bad read.

**What survives process death: only which page is open.** The open player's id lives in
the `SavedStateHandle` ([`PlayersViewModel.kt:40`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt#L40), [`PlayersViewModel.kt:498`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt#L498),
[`PlayersViewModel.kt:506`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt#L506)); a half-typed rename isn't worth restoring. If the restored
player has since gone, `apply` closes the page ([`PlayersViewModel.kt:230-247`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt#L230-L247)). Tests:
[`PlayersViewModelTest.kt:601`](../../app/src/test/kotlin/io/github/valnrys/teambayes/players/PlayersViewModelTest.kt#L601), [`PlayersViewModelTest.kt:590`](../../app/src/test/kotlin/io/github/valnrys/teambayes/players/PlayersViewModelTest.kt#L590), and for a restored
page whose player has gone, [`PlayersViewModelTest.kt:610`](../../app/src/test/kotlin/io/github/valnrys/teambayes/players/PlayersViewModelTest.kt#L610).

**Rename.** The pencil opens a field filled with the current name
([`PlayersViewModel.kt:263-266`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt#L263-L266)). The save rules are in **`commitRename`**
([`PlayersViewModel.kt:290-329`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt#L290-L329)):

- a blank name, or the same name as before, just closes the field;
- a different spelling of their own name is a real change and is allowed;
- a name another player has keeps the field open with a message. It's checked on the
  screen's copy first, then again by storage, in case another tab got there between the
  check and the write;
- a failed write keeps what was typed so you can try again.

**It saves only on the keyboard's Done or the tick.** The original saves when the field
loses focus. On a phone focus moves for reasons that don't mean "save": TalkBack
stepping to the cross, rotating, switching tab, scrolling the row away. Saving then
would store half a name. So Done ([`PlayerList.kt:269-270`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerList.kt#L269-L270)) and the tick save; the
cross and the back gesture abandon the change ([`PlayersRoute.kt:100`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersRoute.kt#L100)). The `id`
parameter means a "Done" from a field that has already closed is ignored, and a second
pencil tapped while a save is running is ignored ([`PlayersViewModel.kt:263-266`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt#L263-L266)).
Tests: [`PlayersViewModelTest.kt:119`](../../app/src/test/kotlin/io/github/valnrys/teambayes/players/PlayersViewModelTest.kt#L119), [`PlayersViewModelTest.kt:200`](../../app/src/test/kotlin/io/github/valnrys/teambayes/players/PlayersViewModelTest.kt#L200),
[`PlayersScreenTest.kt:177`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/players/PlayersScreenTest.kt#L177), [`PlayersScreenTest.kt:189`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/players/PlayersScreenTest.kt#L189).

**The keyboard.** Four things keep it from getting in the way: the first is in the
manifest, the other three in **`PlayerList.kt`**:

- **`adjustResize`** in the manifest ([`AndroidManifest.xml:38`](../../app/src/main/AndroidManifest.xml#L38)): the keyboard shrinks
  the space the screens lay out in, which Compose reads as an inset. Without it Android
  slid the whole window up, pushing the list under the status bar and hiding the buttons
  below a field.
- **The list takes its inset padding outside the list** ([`PlayerList.kt:109-118`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerList.kt#L109-L118)), at
  the bottom too (Players and History both), so the keyboard shrinks the list itself.
- **Focus comes only from a tap.** The pencil and "+ New player" ask for focus once
  (`RowFocus`, [`PlayerList.kt:444`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerList.kt#L444)); a field that focused itself on appearing popped
  the keyboard on every return to the tab. The request is plain state, not saved, so
  rotating doesn't repeat it. Leaving the list clears focus ([`PlayerList.kt:98`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerList.kt#L98)), so
  the keyboard goes with it.
- **`keepInViewWhileFocused`** ([`PlayerList.kt:469`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerList.kt#L469)) scrolls the focused field *and
  its buttons* into view when focus arrives, and again while focused if the keyboard or
  the group grows (a "name taken" message appears under the field). It does nothing when
  either shrinks, so closing the keyboard, or scrolling up the list, doesn't drag you
  back. The decision is a small pure function, `shouldBringIntoView`
  ([`PlayerList.kt:491`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerList.kt#L491)), with its own **`KeepInViewTest`** ([`KeepInViewTest.kt:13`](../../app/src/test/kotlin/io/github/valnrys/teambayes/players/KeepInViewTest.kt#L13),
  6 cases). A focused field only brings itself into view, which left Cancel and Add
  behind the keyboard. *Android idea here: see [learning.md](../learning.md#keeping-a-field-above-the-keyboard).*

Tests: [`PlayersScreenTest.kt:125`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/players/PlayersScreenTest.kt#L125), [`PlayersScreenTest.kt:145`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/players/PlayersScreenTest.kt#L145).

**The row buttons are drawn vector icons** (rename, deactivate, reactivate, delete,
save, cancel), not the web version's emoji, which looked different on every phone and
couldn't follow the theme's colours ([decisions.md](../decisions.md)). Each has a TalkBack name with the
player in it ("Rename Ottoline").

**Deactivate and reactivate** ([`PlayersViewModel.kt:343-361`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt#L343-L361)) use the same
`setActive`. Deactivating says so with an **Undo** in the snackbar, because without
"Show inactive" the row just vanishes and it's easy to tap the wrong one
([`PlayersViewModel.kt:520-523`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt#L520-L523)).

**Delete** asks first ([`PlayersViewModel.kt:370-374`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt#L370-L374)). The bin is only on rows of
players in no game ([`PlayerList.kt:191`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerList.kt#L191), [`PlayerList.kt:229`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerList.kt#L229)). If a match day was
started meanwhile, storage says no at the last moment, and the question turns into
"can't be deleted, deactivate instead" ([`PlayersViewModel.kt:381-403`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt#L381-L403)). Test:
[`PlayersViewModelTest.kt:383`](../../app/src/test/kotlin/io/github/valnrys/teambayes/players/PlayersViewModelTest.kt#L383).

**Add a player** opens the same "Where do they fit?" sheet as match day
([`PlayersViewModel.kt:436-482`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt#L436-L482)), starting in the middle of the ranking, and stores a
starting skill between the neighbours they're dragged to. The web version just added new
players at the default; here a starting skill matters.

### `PlayersRoute.kt`: requests and back

**`PlayersRoute`** ([`PlayersRoute.kt:49-112`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersRoute.kt#L49-L112)) is the only function that knows the
ViewModel; **`PlayersScreen`** ([`PlayersRoute.kt:123-156`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersRoute.kt#L123-L156)) draws plain values. Three
`LaunchedEffect`s ([`PlayersRoute.kt:65-90`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersRoute.kt#L65-L90)) answer the shell:

- a **request** to open a player (from Rankings or History): open their page, then tell
  the shell it's handled so it isn't acted on twice. The route also remembers the
  request it has acted on (`actedOn`), so a repeat of the same id isn't mistaken for a
  new one. The shell keeps the request through rotation until it is handled. If the
  player no longer exists, nothing opens and the screen asks to leave, so you go back
  where you were.
- the open player was **deleted**: leave.
- the Players tab was **tapped again**: cancel any rename and close the page.

Until a request has run, the route draws the requested player's page as "loading" rather
than the page that was open before ([`PlayersRoute.kt:102-106`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersRoute.kt#L102-L106)), so the wrong person
doesn't flash for a frame. The back button says where it goes: "← Players", or "←
Rankings" when `returnTo` is set ([`PlayersRoute.kt:108-110`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersRoute.kt#L108-L110)). Tests:
[`AppShellTest.kt:110`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/AppShellTest.kt#L110), [`AppShellTest.kt:117`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/AppShellTest.kt#L117), [`AppShellTest.kt:124`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/AppShellTest.kt#L124),
[`PlayersScreenTest.kt:253`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/players/PlayersScreenTest.kt#L253).

### The detail page and its chart

**`PlayerDetailPage`** ([`PlayerDetailPage.kt:66-121`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerDetailPage.kt#L66-L121)) shows the name, an "Inactive"
badge if needed, four stat boxes (Skill, W-D-L, Goals, Games;
[`PlayerDetailPage.kt:125-140`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerDetailPage.kt#L125-L140)), and the chart. If reading storage keeps failing, it
says "Couldn't load…" instead of "Loading…" for ever. A player with no games gets "Not
enough games yet for a full rating record." instead of stats
([`PlayerDetailPage.kt:100-102`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerDetailPage.kt#L100-L102)). Someone who has played gets a note that they can be
deactivated but not deleted. Each stat box is read as one phrase, "Skill: 312"
([`PlayerDetailPage.kt:144-162`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerDetailPage.kt#L144-L162)).

**The chart is drawn, not imported.** **`RatingChart`** ([`RatingChart.kt:61-131`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/RatingChart.kt#L61-L131))
draws with Compose's `Canvas`: no chart library, so no new dependency. *Android idea
here: see [learning.md](../learning.md#drawing-with-canvas).*

- **What it plots** ([`PlayerDetailPage.kt:172-174`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerDetailPage.kt#L172-L174)): the player's **starting** rating
  first, then their Skill after each game. The web chart plots games only, because
  everyone started equal there. Here the starting skill is a real choice made on "Where
  do they fit?", so it's the honest left edge, and a player with one game already has a
  line. Under two points there's no chart, just "Not enough games yet for a trend line."
  ([`PlayerDetailPage.kt:113-120`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerDetailPage.kt#L113-L120)).
- **How it's laid out** ([`RatingChart.kt:98-125`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/RatingChart.kt#L98-L125)): the labels are measured first with
  `rememberTextMeasurer` ([`RatingChart.kt:83-89`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/RatingChart.kt#L83-L89)) so the plot starts just right of the
  widest one. Two functions, `x` and `y` ([`RatingChart.kt:110-111`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/RatingChart.kt#L110-L111)), turn a point
  number and a Skill into pixels; the points are evenly spaced, one per game, as in the
  web version. The highest and lowest Skill get a light grid line each with its number
  beside it, or one of each if the line is flat. A `Path` joins the points and a dot
  marks the latest ([`RatingChart.kt:120-124`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/RatingChart.kt#L120-L124)). Under it sit "Start" and the last
  game's date.
- **What TalkBack hears.** A picture has no text. So the chart is one element with a
  spoken summary, "Skill went from 333 at the start to 358 after 9 games. Lowest …,
  highest …" ([`RatingChart.kt:65`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/RatingChart.kt#L65), [`RatingChart.kt:95`](../../app/src/main/kotlin/io/github/valnrys/teambayes/players/RatingChart.kt#L95)), built from a plural
  resource so "1 game" and "9 games" both read properly. `clearAndSetSemantics` hides
  the drawing and its labels so nothing is read twice. *Android idea here: see
  [learning.md](../learning.md#semantics-for-a-chart-and-a-card).*

---

## 6. History

**What it's for:** seeing every finished game and correcting or deleting one.

### The list

**`GameList`** ([`HistoryRoute.kt:232-266`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryRoute.kt#L232-L266)) shows final games newest first, so games on
the same day also come newest-entered first. Each **`GameCard`**
([`HistoryRoute.kt:297-345`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryRoute.kt#L297-L345)) has the date as "Sat 14 Nov 2026" in the phone's language
([`HistoryRoute.kt:269-279`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryRoute.kt#L269-L279), using ICU's skeleton so each locale orders the pieces its
own way), a result badge ("Bibs won", "Non-bibs won", "Draw"), the score, and two
line-ups with "⚽ 2" beside anyone who scored. Tapping a name opens that player
([`HistoryRoute.kt:363`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryRoute.kt#L363)); "Edit" opens the game. Inactive players still show by name.

**Narrow phones.** The two line-ups sit side by side only if the card is at least 260 dp
wide after allowing for the font scale (the width is divided by the font scale);
otherwise they stack ([`HistoryRoute.kt:321-334`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryRoute.kt#L321-L334)).

### `GameDraft`: the edit, as plain data

**`GameDraft`** ([`GameDraft.kt:51-71`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameDraft.kt#L51-L71)) is an edit in progress: the day, who is on each
side, each player's goals, and the score. It knows nothing about Android or storage, so
the laptop tests it, and it's small enough to keep across process death. Its rules copy
match day's record step ([walkthrough 3](03-saving-games.md#the-record-step)): the score is the sum of the goals unless
**Adjust score** is on, and the **winner always follows the score**, never picked on its
own.

- **`toDraft`** ([`GameDraft.kt:90-109`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameDraft.kt#L90-L109)) starts a draft from a stored game. If the
  stored score isn't simply the goal tally (an own goal, an unknown scorer, or a 0–0
  with no goals recorded), Adjust score starts **on** with the stored score typed in, so
  opening and saving a game never quietly changes its score. Tests:
  [`GameDraftTest.kt:51`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/GameDraftTest.kt#L51), [`GameDraftTest.kt:58`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/GameDraftTest.kt#L58).
- **`moved`, `removed`, `added`** ([`GameDraft.kt:155-171`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameDraft.kt#L155-L171)) change the line-ups;
  **`withGoalChange`** ([`GameDraft.kt:174-178`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameDraft.kt#L174-L178)) and **`withTypedScore`**
  ([`GameDraft.kt:195-201`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameDraft.kt#L195-L201)) change goals and score. Typed scores keep only the digits 0
  to 9, at most two.
- **`problem`** ([`GameDraft.kt:112-118`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameDraft.kt#L112-L118)) says why a draft can't be saved yet: an empty
  side, a day after today, or an untouched 0–0 that isn't a result. Future days are
  refused because games replay in date order, so a future date would count after games
  really played before it.
- **`sameAs`** ([`GameDraft.kt:216-221`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameDraft.kt#L216-L221)) decides whether anything *really* changed.
  Plain `==` would say "changed" after moving a player across and back, or removing and
  re-adding someone with no goals. `sameAs` compares what gets saved. Test:
  [`HistoryViewModelTest.kt:496`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/HistoryViewModelTest.kt#L496).

**Two things an edit must not do by accident.**

- **Move the game in replay order.** A game saved at some other time of day (the phone
  changed time zone, or it was imported) would move if every save rewrote its time to
  local noon, and that would shift everyone's ratings just because a goal was corrected.
  So **`toEdit`** ([`GameDraft.kt:127-139`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameDraft.kt#L127-L139)) keeps the stored moment unless the *day*
  was changed. Tests: [`GameDraftTest.kt:172`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/GameDraftTest.kt#L172), [`HistoryViewModelTest.kt:397`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/HistoryViewModelTest.kt#L397).
- **Change who won.** A stored winner that disagrees with the stored score (an imported
  game with a winner but no score, say) is kept as **`keptWinner`**
  ([`GameDraft.kt:46-49`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameDraft.kt#L46-L49)) through unrelated edits. The first change to a goal or a
  score drops it, and the winner follows the score as usual ([`GameDraft.kt:177`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameDraft.kt#L177),
  [`GameDraft.kt:200`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameDraft.kt#L200), [`GameDraft.kt:207`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameDraft.kt#L207)). Tests: [`GameDraftTest.kt:191`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/GameDraftTest.kt#L191),
  [`GameDraftTest.kt:207`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/GameDraftTest.kt#L207), [`HistoryViewModelTest.kt:408`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/HistoryViewModelTest.kt#L408).

### `SavedEdit`: an edit that survives the app being killed

**`SavedEdit`** ([`SavedEdit.kt:18-65`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/SavedEdit.kt#L18-L65)) writes each part of a draft under its own key
in the `SavedStateHandle`: the game id, the day as a day number, the two sides, the
goals as two matching lists (ids, counts), the typed score, the stored moment and the
kept winner ([`SavedEdit.kt:32-44`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/SavedEdit.kt#L32-L44)). Names are never saved; they're read from storage
again. **`readFrom`** ([`SavedEdit.kt:47-64`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/SavedEdit.kt#L47-L64)) returns `null` if anything is missing.
"Is an edit open?" is simply "is there a game id". *Android idea here: see
[learning.md](../learning.md#savedstatehandle-for-an-edit-in-progress).* Test: [`GameDraftTest.kt:222`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/GameDraftTest.kt#L222).

### `HistoryViewModel`

**`HistoryViewModel`** ([`HistoryViewModel.kt:111-422`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryViewModel.kt#L111-L422)) combines the games and the
players into the list ([`HistoryViewModel.kt:139`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryViewModel.kt#L139)) and handles the edit.

- **After a restart the edit is checked against storage.** The restored draft starts
  with `original = null` ([`HistoryViewModel.kt:129`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryViewModel.kt#L129)), meaning "storage not read yet",
  and until it is read the edit counts as changed ([`HistoryViewModel.kt:58-59`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryViewModel.kt#L58-L59)), so
  Back still asks "Discard your edits?". Once the game arrives, `original` is filled in;
  if the game has gone, the edit closes with a notice ([`HistoryViewModel.kt:150-189`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryViewModel.kt#L150-L189)).
  Tests: [`HistoryViewModelTest.kt:316`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/HistoryViewModelTest.kt#L316), [`HistoryViewModelTest.kt:333`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/HistoryViewModelTest.kt#L333).
- **A player deleted while you're adding them.** Someone added to an edit may have been
  deleted on the Players tab since (it's allowed while they have no games). Saving them
  would fail every time, so they are dropped from the draft with a notice
  ([`HistoryViewModel.kt:162-168`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryViewModel.kt#L162-L168)). Test: [`HistoryViewModelTest.kt:458`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/HistoryViewModelTest.kt#L458).
- **Save** ([`HistoryViewModel.kt:330-362`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryViewModel.kt#L330-L362)) does nothing while there's a problem,
  nothing has changed, or a write is running. `busy` ([`HistoryViewModel.kt:74-89`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryViewModel.kt#L74-L89))
  makes every other action wait, so a double tap can't save twice. "Today" is asked for
  afresh at save time, because the app can stay open past midnight. A failed save keeps
  the edit open with a notice, so nothing typed is lost. Tests:
  [`HistoryViewModelTest.kt:235`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/HistoryViewModelTest.kt#L235), [`HistoryViewModelTest.kt:251`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/HistoryViewModelTest.kt#L251).
- **Delete** ([`HistoryViewModel.kt:376-402`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryViewModel.kt#L376-L402)) asks first ("Everyone's ratings will be
  recalculated without it"). The game's id is held in `deletingId`
  ([`HistoryViewModel.kt:135`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/HistoryViewModel.kt#L135)) while the delete runs, so the game vanishing from
  storage isn't reported as a surprise ("that game no longer exists") to the person who
  deleted it. A game deleted elsewhere mid-edit closes the edit with that notice. Test:
  [`HistoryViewModelTest.kt:305`](../../app/src/test/kotlin/io/github/valnrys/teambayes/history/HistoryViewModelTest.kt#L305).

### The edit page

**`EditPage`** ([`GameEditPage.kt:93-164`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameEditPage.kt#L93-L164)) copies the record step's layout: the body
scrolls, and the footer is pinned ([`GameEditPage.kt:98`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameEditPage.kt#L98), [`GameEditPage.kt:149-161`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameEditPage.kt#L149-L161)).
Only **Back** and **Save** are pinned, side by side with Save given 1.6 times Back's
width so the longer label fits on a 360 dp phone ([`GameEditPage.kt:154`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameEditPage.kt#L154)); if they
still don't fit, **`ButtonRow`** ([`TeamComponents.kt:328-363`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/TeamComponents.kt#L328-L363)) stacks them at full
width rather than break a label over two lines; everything else, including "Delete game"
at the very end ([`GameEditPage.kt:135-146`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameEditPage.kt#L135-L146)), scrolls with the page, so a rare and
destructive action doesn't take pinned space from the players. It differs from the
record step in two ways: each goal row also has "Move to …" and "Remove" (the line-ups
can change here), and a one-line **`ResultLine`** ([`GameEditPage.kt:171-203`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameEditPage.kt#L171-L203)) replaces
the three result tiles. The line is a polite **live region**, so TalkBack speaks the new
result whenever a goal changes it.

**The date picker speaks UTC.** Material's date picker talks in milliseconds at midnight
**UTC**. The page converts the day with UTC, never the phone's zone, or it could show
the day before ([`GameEditPage.kt:453-455`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameEditPage.kt#L453-L455)). Days after today can't be picked
([`GameEditPage.kt:448`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameEditPage.kt#L448)), and the picker is keyed on today
([`GameEditPage.kt:424-428`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameEditPage.kt#L424-L428)) so it starts again with the new limit if midnight passes
while it's open. *Android idea here: see [learning.md](../learning.md#a-date-picker-speaks-utc).*

**Add a player** lists every stored player not already in the game, inactive ones marked
([`GameEditPage.kt:358`](../../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameEditPage.kt#L358)), so someone who was deactivated after the game can still be
put back in it.

---

## 7. Match day changes

**What it's for:** making the older screen safe now that other tabs can change what it
depends on.

With tabs, a player can be deactivated or deleted on the Players tab while match day has
them ticked or on the teams being picked; a game can be edited or deleted on History
while match day's done step shows it. Two changes in `MatchDayViewModel` cover that, and
the footers got a tidy.

**A player who leaves the roster.** **`withoutMissingPlayers`**
([`MatchDayViewModel.kt:1398-1422`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L1398-L1422)) runs whenever the roster changes
([`MatchDayViewModel.kt:496`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L496)). A ticked player who has gone is **unticked**. If the
proposals, the manual board or the confirm step include someone who has gone, those
teams are **dropped** and the organiser lands on the roster with a short notice: the
same rule match day already used when a saved match day comes back after process death.
Better that than a crash or a chip with no name. A run of the balancer for a ticked
player who has gone is cancelled too ([`MatchDayViewModel.kt:426-429`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L426-L429)). It doesn't
apply while Confirm is saving, since that save finishes or fails on its own. The record
and done steps are left alone: their game is in storage, shows an inactive player by
name, and a player in a game can't be deleted. Tests: [`MatchDayViewModelTest.kt:1874`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1874),
[`MatchDayViewModelTest.kt:1885`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1885), [`MatchDayViewModelTest.kt:1897`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1897),
[`MatchDayViewModelTest.kt:1907`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1907), [`MatchDayViewModelTest.kt:1927`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1927).

**The done step follows edits.** The done step shows the game just finished and how it
moved everyone's Skill. If that game is edited on History (or an earlier game, which
moves this game's changes), the result and the movement are worked out again; if it's
deleted, match day goes back to an empty roster with a notice saying why. One pipeline
does it ([`MatchDayViewModel.kt:443-455`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L443-L455)): the done step's game id is combined with the
list of final games, so it re-runs when either changes; `mapLatest` cancels a read still
working when a newer change arrives, so an out-of-date result can't land last; and
`keepWatching` tries again after a failed read, for as long as it takes.
**`readFinished`** ([`MatchDayViewModel.kt:1118-1132`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L1118-L1132)) reads the game afresh from
storage (not from the list that triggered it, which can be a moment behind a game just
finalised), and **`showFinished`** ([`MatchDayViewModel.kt:1146-1171`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L1146-L1171)) shows it only if
that game is still the one on screen. If the movement can't be worked out,
`readFinished` shows the up-to-date result at once and then **retries inside itself**: a
pause of one second, doubling up to 30, then another try
([`MatchDayViewModel.kt:1118-1132`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L1118-L1132)). Waiting there, not in the outer watcher, means a
newer edit, a delete or leaving the done step cancels the wait the moment it happens;
the watcher still handles a failure to read the game itself. While it waits, the
movement already on screen stays **only if it was worked out from exactly this game**: a
private **`MovementBasis`** ([`MatchDayViewModel.kt:1089-1101`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L1089-L1101)) records the game id,
who was on each side, the result and the day, and is compared with the game just read.
Any difference (a player moved from winners to losers would otherwise still show a rise)
shows "not available" until a retry works. **One gap is accepted:** an edit to an
*earlier* game changes this game's movement without changing this game, so a kept
movement can be out of date until a retry works; catching it would mean comparing every
earlier game. **`freshRoster`** ([`MatchDayViewModel.kt:1183-1196`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt#L1183-L1196)) is the empty
starting state, shared with "Start another match day". *Android idea here: see
[learning.md](../learning.md#flatmaplatest).* Tests: [`MatchDayViewModelTest.kt:1114`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1114),
[`MatchDayViewModelTest.kt:1134`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1134), and the races between an edit and the movement being
worked out ([`MatchDayViewModelTest.kt:1157`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1157), [`MatchDayViewModelTest.kt:1179`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1179),
[`MatchDayViewModelTest.kt:1233`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1233)), the retries with their growing pause
([`MatchDayViewModelTest.kt:1266`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1266)), the kept movement
([`MatchDayViewModelTest.kt:1298`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1298)), a player who changed sides dropping the old
movement ([`MatchDayViewModelTest.kt:1318`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1318)), an edit during a pause showing at once
([`MatchDayViewModelTest.kt:1349`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1349)), a restored done step keeping its movement when the
first refresh fails ([`MatchDayViewModelTest.kt:1375`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1375)) and the retries stopping once
the step has gone ([`MatchDayViewModelTest.kt:1398`](../../app/src/test/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModelTest.kt#L1398)).

**Footers.** The tab bar takes height, so match day's footers were tidied too. A pair of
footer buttons sits side by side only when both labels fit their half on one line, and
otherwise stacks ([`TeamComponents.kt:328-363`](../../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/TeamComponents.kt#L328-L363)); the roster's pair reads "Pick
manually" and "Generate (n) →" so it fits a 360 dp phone. The done step pins only "Start
another match day", and "View full Rankings →" ends the movement list.

---

## 8. Testing

**What it's for:** proving that edits and deletes can't leave anything inconsistent, and
that each screen does what it says.

### On the laptop

The last full count, from the `@Test` annotations in the files, is **346 app tests on
the laptop** (167 before this milestone; 20 of the 179 new ones are in the match-day
tests), **87 engine tests** (unchanged) and **84 on a phone or emulator** (38 before).

- **`AppNavigationTest`** ([`AppNavigationTest.kt:21-136`](../../app/src/test/kotlin/io/github/valnrys/teambayes/AppNavigationTest.kt#L21-L136), 12 tests) pins the tab
  rules: back from any tab but Match day goes to Match day
  ([`AppNavigationTest.kt:21`](../../app/src/test/kotlin/io/github/valnrys/teambayes/AppNavigationTest.kt#L21)); a player opened from Rankings returns to Rankings
  ([`AppNavigationTest.kt:32`](../../app/src/test/kotlin/io/github/valnrys/teambayes/AppNavigationTest.kt#L32)); choosing a tab by hand forgets the way back; tapping
  Players while on Players asks for the list ([`AppNavigationTest.kt:69`](../../app/src/test/kotlin/io/github/valnrys/teambayes/AppNavigationTest.kt#L69)); a request or
  a list request never acted on is dropped by a tab tap ([`AppNavigationTest.kt:82`](../../app/src/test/kotlin/io/github/valnrys/teambayes/AppNavigationTest.kt#L82),
  [`AppNavigationTest.kt:92`](../../app/src/test/kotlin/io/github/valnrys/teambayes/AppNavigationTest.kt#L92)); and everything survives a save and restore
  ([`AppNavigationTest.kt:125`](../../app/src/test/kotlin/io/github/valnrys/teambayes/AppNavigationTest.kt#L125)).
- **`StandingsTest`** ([`StandingsTest.kt:48-125`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/StandingsTest.kt#L48-L125), 11 tests): form is in replay order
  whatever order games arrive in, and keeps five; same-day games order by entry time
  ([`StandingsTest.kt:66`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/StandingsTest.kt#L66)); provisional until three games ([`StandingsTest.kt:73`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/StandingsTest.kt#L73));
  the last history point equals the current rating ([`StandingsTest.kt:117`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/StandingsTest.kt#L117)).
- **`GameEditRulesTest`** ([`GameEditRulesTest.kt:31`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/GameEditRulesTest.kt#L31), 5 tests): what makes a game
  `EDITED`, and what doesn't.
- **`RatingsSkewTest`** ([`RatingsSkewTest.kt:32-119`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/RatingsSkewTest.kt#L32-L119), 6 tests): the pair check, a
  deleted player skipped rather than replayed, and `keepWatching`'s retry and reset,
  using virtual time so the waits cost nothing. **`PhoneClockTest`** (3 tests,
  [`PhoneClockTest.kt:19`](../../app/src/test/kotlin/io/github/valnrys/teambayes/data/PhoneClockTest.kt#L19)) changes the JVM's default zone and checks the clock follows
  it.
- **`RankingsViewModelTest`** (8 tests), **`PlayersViewModelTest`** (46),
  **`GameDraftTest`** (24) and **`HistoryViewModelTest`** (38) drive each screen's
  logic. The Players tests include the races: another pencil tapped while a save runs
  ([`PlayersViewModelTest.kt:200`](../../app/src/test/kotlin/io/github/valnrys/teambayes/players/PlayersViewModelTest.kt#L200)), a delete refused at the last moment
  ([`PlayersViewModelTest.kt:383`](../../app/src/test/kotlin/io/github/valnrys/teambayes/players/PlayersViewModelTest.kt#L383)), the same notice twice being two notices
  ([`PlayersViewModelTest.kt:312`](../../app/src/test/kotlin/io/github/valnrys/teambayes/players/PlayersViewModelTest.kt#L312)).
- **Fakes with gates**, as in [walkthrough 3](03-saving-games.md#on-the-laptop-fakes-with-gates). The in-memory repositories
  ([`InMemoryRepositories.kt:52-132`](../../app/src/test/kotlin/io/github/valnrys/teambayes/fakes/InMemoryRepositories.kt#L52-L132), [`InMemoryRepositories.kt:294-326`](../../app/src/test/kotlin/io/github/valnrys/teambayes/fakes/InMemoryRepositories.kt#L294-L326)) gained the
  new writes, and a fake players list can be tied to a fake game list so that "in a
  game" and the delete guard follow each other. The game fake can be told which players
  exist ([`InMemoryRepositories.kt:182`](../../app/src/test/kotlin/io/github/valnrys/teambayes/fakes/InMemoryRepositories.kt#L182)), and both have write gates to hold a save
  half-way.

### On a phone or emulator

- **Repositories on the real database:** rename, duplicates in other alphabets
  ([`PlayerRepositoryTest.kt:41`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/PlayerRepositoryTest.kt#L41), [`PlayerRepositoryTest.kt:110`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/PlayerRepositoryTest.kt#L110)), delete refused for
  pending or final games ([`PlayerRepositoryTest.kt:167`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/PlayerRepositoryTest.kt#L167)), update and delete a final
  game ([`GameRepositoryTest.kt:203`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/GameRepositoryTest.kt#L203), [`GameRepositoryTest.kt:261`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/GameRepositoryTest.kt#L261),
  [`GameRepositoryTest.kt:281`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/GameRepositoryTest.kt#L281)), standings that follow edits and deletes
  ([`RatingsRepositoryTest.kt:91`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/RatingsRepositoryTest.kt#L91)) and a history that ends at the current rating
  ([`RatingsRepositoryTest.kt:112`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/RatingsRepositoryTest.kt#L112)).
- **`AppShellTest`** ([`AppShellTest.kt:59-142`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/AppShellTest.kt#L59-L142), 6 tests) taps through the real bar:
  ticks on Match day survive a trip to another tab ([`AppShellTest.kt:59`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/AppShellTest.kt#L59)); back goes
  to Match day ([`AppShellTest.kt:76`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/AppShellTest.kt#L76)); a player opened from Rankings returns by the
  gesture and by the button ([`AppShellTest.kt:110`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/AppShellTest.kt#L110), [`AppShellTest.kt:117`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/AppShellTest.kt#L117)); tapping
  Players again shows the list ([`AppShellTest.kt:124`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/AppShellTest.kt#L124)); the chosen tab survives a save
  and restore ([`AppShellTest.kt:133`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/AppShellTest.kt#L133)).
- **Screen tests:** Players (15; [`PlayersScreenTest.kt:104-258`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/players/PlayersScreenTest.kt#L104-L258)), Rankings (3;
  [`RankingsScreenTest.kt:67`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/rankings/RankingsScreenTest.kt#L67), [`RankingsScreenTest.kt:86`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/rankings/RankingsScreenTest.kt#L86)) and History (4;
  [`HistoryScreenTest.kt:92-134`](../../app/src/androidTest/kotlin/io/github/valnrys/teambayes/history/HistoryScreenTest.kt#L92-L134), including editing a goal, Back asking before
  discarding, and a delete that asks first).

### The emulator, not your phone

Unchanged from [walkthrough 3](03-saving-games.md#the-emulator-not-your-phone), and more important now that there are screens that
delete things. **Run instrumented tests on an emulator or a spare phone, never on the
phone that holds the group's games.**

---

## 9. Known gaps

- **No export yet.** Backup is off on purpose, so the games live only on this phone.
  Uninstalling the app deletes them, and editing or deleting a game here can't be
  undone. The JSON export is the next milestone.
- **Release signing and shrinking are still to come.** R8, which strips unused code from
  release builds, is deferred to the release-signing work so both can be tested
  together. The permission guard still doesn't check the test APK.
- **The bottom bar stays visible in landscape.** It hides for the keyboard but not when
  the phone is turned on its side, which leaves match day a short list to scroll.
- **A player's Skill can be negative.** Skill is `(mu − 2 × sigma) × 40`
  ([`Skill.kt:14`](../../app/src/main/kotlin/io/github/valnrys/teambayes/data/Skill.kt#L14)): a cautious score that subtracts two uncertainties. A player who
  starts near the bottom of the ranking and loses a few games can go below zero, and
  Rankings and the chart just show the minus sign. It's honest, but it may look odd.
- **The replay grows with history.** Every change replays every final game. That's
  milliseconds for years of weekly games, but it isn't free, and Rankings, Players and
  the done step each ask for their own replay.
- **Rankings lists only players with a final game.** Anyone who has only been added, or
  only appears in the unfinished game, isn't shown.

---

## 10. Questions you might ask

**Why not use Navigation Compose?** There are four tabs, each with at most one inner
page, and one request between them. An enum, one saved value and a few rules cover that
with nothing new to learn. A navigation library earns its place when there are real back
stacks to manage: deep links, or screens several levels deep.

**Why are the ViewModels tied to the activity?** A ViewModel made inside a tab would be
dropped the moment the tab left the screen, taking a half-typed name or an edit in
progress with it. Tied to the activity, it lives as long as the app is open.

**Why does renaming not save when I tap away?** The original does. On a phone, focus
leaves a field for reasons that don't mean "save": TalkBack moving to the cross button,
rotating the phone, switching tab. Saving then would store half a name. Done and the
tick save; the cross and Back abandon.

**Why can't I delete a player who has played?** Their games are part of everyone else's
rating. Deleting them would silently change the rating of everyone they played with or
against. Deactivate them instead: they leave the match-day roster, and their history
stays.

**Isn't it dangerous to edit or delete a finished game?** It's safe because ratings are
never stored. Change a game and the next replay changes every rating after it. What
can't be undone is the edit itself, until export arrives.

**I fixed a game's date on History and its winner still disagrees with the score. Why?**
The game was probably stored with a winner that disagrees with its score (an imported
game with a winner and no score, say). The winner is kept through edits that don't touch
a goal or the score, so an unrelated fix can't quietly change who won. Change a goal or
a score and the winner follows the score.

**Why does the chart start with "Start" and not a date?** The first point isn't a game:
it's the skill the player was given when they joined (the first-run ranking, or "Where
do they fit?"). The original chart has no such point because everyone started equal
there.

**Why does a match-day list drop the teams when I deactivate someone?** The proposals
were built for those exact players. A team with someone who's gone would show a chip
with no name or rating, so the teams are dropped and you're told. Ticks you'd made for
everyone else stay.

**Why are Rankings cards and not a table?** The web table scrolls sideways below 520
pixels, which hides columns on a phone, and at large font sizes the visible ones
collide. A card per player shows everything without scrolling sideways, and TalkBack
reads one sentence per card.

**Can I run the tests on my phone?** Please don't, if it holds real games. Use an
emulator.
