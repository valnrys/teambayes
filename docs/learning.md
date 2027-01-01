# Learning log

Notes on the Kotlin and Android ideas I meet while building TeamBayes, in plain words,
with snippets from the real code. Newest entry last.

## Milestone 1: the engine (no Android yet)

This milestone is pure Kotlin: no screens, no Android yet. It is the maths that rates
players and balances teams.

### Gradle
Gradle is the build tool. It downloads libraries, compiles the code and runs the tests.
The **wrapper** (`gradlew`) is a small script that fetches the exact Gradle version the
project wants, so everyone builds the same way. See
[gradle-wrapper.properties](../gradle/wrapper/gradle-wrapper.properties).
The **version catalogue** keeps version numbers in one file:

```toml
kotlin = "2.4.21"
```
See [libs.versions.toml](../gradle/libs.versions.toml).

### A module, `jvmToolchain` and `-Xjdk-release`
A module is a self-contained chunk of a project. `:engine` is ours, listed in
[settings.gradle.kts](../settings.gradle.kts). Its build file says which Java to use:

```kotlin
jvmToolchain(21)
freeCompilerArgs.add("-Xjdk-release=17")
```
`jvmToolchain(21)` compiles with JDK 21. `-Xjdk-release=17` limits the code to the Java 17
library, so it can't use anything newer than Android supports. See
[engine/build.gradle.kts](../engine/build.gradle.kts).

### `object`
An `object` is a single, ready-made instance: no need to create one.

```kotlin
object EngineConfig {
    const val MU0: Double = 25.0
}
```
You just write `EngineConfig.MU0`. (Trimmed: the real object has more constants.) Good for constants and helpers. See
[Config.kt](../engine/src/main/kotlin/io/github/valnrys/teambayes/engine/Config.kt).

### `data class`
A class for holding values. Kotlin writes equality, printing and copying for you.

```kotlin
data class Rating(val mu: Double, val sigma: Double) {
```
(Trimmed: the body checks the values.)
See [Rating.kt](../engine/src/main/kotlin/io/github/valnrys/teambayes/engine/Rating.kt).

### `enum class`
A fixed list of choices, which can carry values of their own.

```kotlin
enum class Outcome(val rankA: Int, val rankB: Int) {
    A_WINS(0, 1),
    B_WINS(1, 0),
    DRAW(0, 0),
}
```
(Simplified: the KDoc on each entry is left out.) There is no way to have a fourth
result by accident. Same file as above.

### `sealed interface`
Like an enum, but each choice can carry different data. The compiler knows every
possible case, so it can check you handled them all.

```kotlin
sealed interface BalanceResult {
    data class Splits(val splits: List<Split>, val sampled: Boolean) : BalanceResult
    data class Impossible(val reason: Reason) : BalanceResult
}
```
(Simplified: the real file has doc comments between these lines.)
See [Balancer.kt](../engine/src/main/kotlin/io/github/valnrys/teambayes/engine/Balancer.kt).

### `require`
`require` checks an input and stops with a clear message if it's bad.

```kotlin
require(nPlayers >= 2) { "A game needs at least two players, was $nPlayers" }
```
Bad inputs fail at the door, not three steps later as a strange number. See
[Config.kt](../engine/src/main/kotlin/io/github/valnrys/teambayes/engine/Config.kt).

### `internal`
`internal` means "visible inside this module only". The normal-distribution maths is
an implementation detail, so the rest of the world can't depend on it:

```kotlin
internal object NormalDist {
```
See [NormalDist.kt](../engine/src/main/kotlin/io/github/valnrys/teambayes/engine/NormalDist.kt).

### KDoc
KDoc is a comment written above code in `/** ... */`. Tools show it on hover, and
`[Name]` links to other code:

```kotlin
/** No splits could be made, for the given [reason]. */
data class Impossible(val reason: Reason) : BalanceResult
```
Here `[reason]` links to the parameter. Every public piece of the engine has one. See
[Balancer.kt](../engine/src/main/kotlin/io/github/valnrys/teambayes/engine/Balancer.kt).

### Tests: `kotlin.test` and JUnit 5
`kotlin.test` gives us `@Test`, and JUnit 5 is the runner that finds and runs them
(`useJUnitPlatform()` in the build file). Run them with `./gradlew :engine:test`.

```kotlin
@Test
fun `every player's new mu and sigma match in every case`() {
```
Backticks let a test name be a sentence. See
[RateFixtureTest.kt](../engine/src/test/kotlin/io/github/valnrys/teambayes/engine/RateFixtureTest.kt).

### Why fixture tests, and mutation checks
A fixture test compares our answers with answers from the reference Python package, so
it doesn't depend on our own idea of "right". A **mutation check** is a deliberate
break: change a sign or a constant, and confirm a test fails. If nothing fails, the
tests weren't really guarding that line. Passing tests only mean something if they
can also fail.

### Why floating-point order matters
Computers round decimals, so `(a + b) + c` can differ from `a + (b + c)` in the last
digits. To match the reference we add things in the same order it does:

```kotlin
for (player in team.sortedByDescending { it.ordinal }) {
```
See [ThurstoneMostellerFull.kt](../engine/src/main/kotlin/io/github/valnrys/teambayes/engine/ThurstoneMostellerFull.kt).

## Milestone 2: match day on a phone

This milestone adds the Android app: match day, from ticking who's playing to confirming
two teams, using the engine from milestone 1. The full tour is in
[walkthrough/02-match-day.md](walkthrough/02-match-day.md).

### An app module and its build file
`:app` is a second module, built by the Android Gradle Plugin instead of plain Kotlin.
Its `build.gradle.kts` names the app and the Android versions it supports:

```kotlin
defaultConfig {
    applicationId = "io.github.valnrys.teambayes"
    minSdk = 26
    targetSdk = 37
```
(Simplified: the version and test-runner lines are left out.) The application ID is the
app's permanent name on a phone and on Google Play. See
[app/build.gradle.kts](../app/build.gradle.kts).

### The manifest and permissions
The manifest is an XML file that tells Android what the app is: its icon, its screens,
and what it may do. Anything risky, like going online, needs a `<uses-permission>`
line. Libraries bring manifests too, and the build merges them all, which is why
TeamBayes checks the *merged* one.

```xml
<application
    android:allowBackup="false"
    android:usesCleartextTraffic="false"
```
(Simplified: the other attributes are left out.) See
[AndroidManifest.xml](../app/src/main/AndroidManifest.xml).

### Activity and `setContent`
An Activity is a window Android creates and destroys for you; it's what the launcher
icon opens. `setContent` hands that window to Compose, the code-based UI toolkit:

```kotlin
setContent {
    TeamBayesTheme {
        TeamBayesApp(container)
    }
}
```
See [MainActivity.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/MainActivity.kt).

### Composable functions and recomposition
A function marked `@Composable` describes part of the screen from its arguments. It
doesn't return anything; it emits UI.

```kotlin
@Composable
private fun PlayerRow(name: String, checked: Boolean, onToggle: () -> Unit) {
```
When the state it read changes, Compose calls it again (a **recomposition**) and
updates only what changed. You never "set" a checkbox; you redraw with `checked = true`.
See [RosterStep.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/RosterStep.kt).

### State hoisting
"Hoisting" state means moving it up and out of a composable, so the composable just
takes values and reports events. `MatchDayRoute` holds the link to the ViewModel and
passes plain values down, with the ViewModel seen only as an interface of actions:

```kotlin
fun MatchDayRoute(
    container: AppContainer,
    viewModel: MatchDayViewModel = viewModel(factory = MatchDayViewModel.factory(container)),
) {
    // collectAsStateWithLifecycle stops listening while the app is in the background.
    val state by viewModel.state.collectAsStateWithLifecycle()
    MatchDayScreen(state = state, actions = viewModel)
```
(Simplified: the closing brace is left out.) So `MatchDayScreen` can be previewed with
made-up data. See
[MatchDayScreen.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayScreen.kt).

### `ViewModel` and `StateFlow`
A `ViewModel` holds a screen's state and survives rotation, when the Activity itself is
rebuilt. A `StateFlow` is a value you can watch: it always has a current value and tells
watchers when it changes.

```kotlin
private val _state = MutableStateFlow(MatchDayUiState(players = emptyList(), loading = true, playDate = today(), today = today()))
val state: StateFlow<MatchDayUiState> = _state.asStateFlow()
```
(Simplified: the doc comment between the lines is left out.) Private and writable
inside, read-only outside. See
[MatchDayViewModel.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt).

### A step machine in one `StateFlow`
Match day has four screens, but there's no navigation library: the state has a `step`
field, an `enum class Step { ROSTER, GENERATE, MANUAL, CONFIRM }`, and the screen draws
whichever step it says:

```kotlin
when (state.step) {
    Step.ROSTER -> RosterStep(state, actions, innerPadding)
    Step.GENERATE -> PickSplitStep(state, actions, innerPadding)
    Step.MANUAL -> ManualStep(state, actions, innerPadding)
    Step.CONFIRM -> ConfirmStep(state, actions, innerPadding)
}
```
Moving between screens is just a new state, so it's tested like any other change. See
[MatchDayScreen.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayScreen.kt).

### `viewModelScope` and `Dispatchers.Default`
A coroutine is a lightweight task that can pause without blocking a thread.
`viewModelScope` runs coroutines that are cancelled when the ViewModel is cleared, and
`withContext` moves one block of work to another thread pool. `Dispatchers.Default` is
the pool for CPU-heavy work, so the main thread stays free to draw.

```kotlin
generateJob = viewModelScope.launch {
    val result = withContext(generateDispatcher) { Balancer.balance(roster, locks, k = OPTIONS) }
```
(Simplified: the rest of the block is left out. `generateDispatcher` defaults to
`Dispatchers.Default`.) See
[MatchDayViewModel.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/MatchDayViewModel.kt).

### Material 3 theming
Material 3 is Google's design system. `MaterialTheme` hands colours, text styles and
corner shapes to everything inside it, so components pick them up without being told:

```kotlin
MaterialTheme(
    colorScheme = if (darkTheme) DarkColors else LightColors,
    typography = TeamBayesMaterialTypography,
    shapes = TeamBayesMaterialShapes,
    content = content,
)
```
See [Theme.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/ui/theme/Theme.kt).

### Bundled fonts and `FontFamily`
Font files placed in `res/font` ship inside the app, so nothing is downloaded. A
`FontFamily` groups the files of one typeface, and Compose picks the file that matches
the weight and style a text style asks for:

```kotlin
val InstrumentSerif = FontFamily(
    Font(R.font.instrument_serif_regular, FontWeight.Normal, FontStyle.Normal),
    Font(R.font.instrument_serif_italic, FontWeight.Normal, FontStyle.Italic),
)
```
`R.font.instrument_serif_regular` is the id Android generates for the file. See
[Type.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/ui/theme/Type.kt).

### A `CompositionLocal` for extra colours
A `CompositionLocal` is a value that every composable inside a provider can read,
without passing it through every function. TeamBayes uses one for the colours Material
has no slot for, such as amber:

```kotlin
private val LocalTeamBayesColors = staticCompositionLocalOf { DarkTeamBayesColors }

val MaterialTheme.teamBayesColors: TeamBayesColors
    @Composable @ReadOnlyComposable get() = LocalTeamBayesColors.current
```
(Simplified: the doc comment is left out.) The theme provides the light or dark set, and
screens write `MaterialTheme.teamBayesColors.amber`. Same file as Material 3 theming.

### `Modifier.weight` and scrolling one part of a screen
In a `Column`, `Modifier.weight(1f)` gives a child whatever height the others leave over.
Put a scrolling list in that child and only the list scrolls; everything above and below
it stays where it is. That's how every match-day step keeps its buttons on screen:

```kotlin
Box(
    modifier = Modifier
        .weight(1f)
        .fillMaxWidth()
        .clipToBounds()
        .semantics { isTraversalGroup = true },
) { body() }
```
(Simplified: the footer below it is left out.) The footer is measured first, and the
body fills the rest. `clipToBounds()` stops the scrolled content drawing over the footer.
See
[TeamComponents.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/TeamComponents.kt).

### Semantics for TalkBack
TalkBack is Android's screen reader. It doesn't see pixels; it reads **semantics**, a
description of each element. Modifiers add to it: `toggleable` makes a row one checkbox,
`heading()` marks a title, and a polite `liveRegion` is announced when it changes.

```kotlin
.toggleable(value = checked, role = Role.Checkbox, onValueChange = { onToggle() }),
```
See [RosterStep.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/RosterStep.kt).

### `selectableGroup` and radio semantics
To TalkBack, three cards where exactly one is chosen should sound like radio buttons.
`selectable(role = Role.RadioButton)` makes each card one choice, and `selectableGroup()`
on their parent says they belong together, so TalkBack can say "1 of 3":

```kotlin
.selectable(
    selected = chosen,
    enabled = enabled,
    role = Role.RadioButton,
    onClick = { actions.selectSplit(index) },
),
```
(Simplified: the card around it is left out.) See
[PickSplitStep.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/PickSplitStep.kt).

### JVM tests vs instrumented tests
`app/src/test` holds **JVM tests**: they run on the laptop in seconds, with no phone,
but they have no real Android. `app/src/androidTest` holds **instrumented tests**: they
install on a phone or emulator and can drive the real screen.

```kotlin
// JVM unit tests (app/src/test).
testImplementation(libs.junit)
// Instrumented tests, which run on a phone (app/src/androidTest).
androidTestImplementation(libs.androidx.test.runner)
```
(Simplified: other test libraries are left out.) Run them with `./gradlew test` and
`./gradlew :app:connectedDebugAndroidTest`. See
[app/build.gradle.kts](../app/build.gradle.kts).

## Milestone 3: saving games

This milestone stores players and games on the phone, so the app remembers the group,
records results and survives being killed. The full tour is in
[walkthrough/03-saving-games.md](walkthrough/03-saving-games.md).

### Room: entities, DAOs and the database
Room is Google's library over SQLite. An **entity** is a class that describes a table, a
**DAO** (data access object) is an interface of queries, and a `@Database` class ties
them together. Room writes the SQL plumbing for you and checks every query when the app
builds.

```kotlin
@Entity(
    tableName = "players",
    indices = [Index(value = ["name"], unique = true)],
)
data class PlayerEntity(
    @PrimaryKey val id: String,
```
(Simplified: the other columns are left out.) See
[Entities.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Entities.kt) and
[Daos.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/Daos.kt).

### KSP: code that writes code
KSP (Kotlin Symbol Processing) is a compiler plugin that reads annotations such as
`@Entity` and `@Dao` and generates Kotlin from them while the app builds. Room's code
generator runs through it, which is why it's added with `ksp(...)` rather than
`implementation(...)`:

```kotlin
ksp(libs.androidx.room.compiler)
```
The generated code never appears in the source tree, but it's real Kotlin, compiled with
the rest. See [app/build.gradle.kts](../app/build.gradle.kts).

### `Flow` from a database
A DAO query can return a `Flow`. Room then re-runs it whenever a table it reads changes,
and sends the new answer to whoever is collecting. Screens never ask "has anything
changed?"; the change arrives.

```kotlin
override val players: Flow<List<StoredPlayer>> =
    dao.observeAll().map { rows -> rows.map { it.toStoredPlayer() } }
```
`map` turns each answer from database rows into the app's own type on the way past. See
[Players.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/data/Players.kt).

### Transactions
A transaction is a group of database statements that happens completely or not at all.
If the phone dies half-way, the database rolls back to before it started:

```kotlin
database.withWriteTransaction {
    // The appearances go with it: the foreign key cascades the delete.
    games.getPending()?.let { games.deletePendingGame(it.id) }
}
```
Every write in TeamBayes's repositories runs inside one, so a game is never saved without
its players. See [Games.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/data/Games.kt).

### The `Application` class
Android creates one `Application` object per app process, before any screen, and keeps it
until the process ends. It's the natural home for things the whole app shares, such as the
database. The manifest names it with `android:name`.

```kotlin
override fun onCreate() {
    super.onCreate()
    container = createContainer()
}
```
(Simplified: the class around it is left out.) See
[TeamBayesApplication.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/TeamBayesApplication.kt).

### `SavedStateHandle` in depth
A ViewModel survives rotation, but not **process death**: Android killing a backgrounded
app to free memory, then restarting it when the user comes back. A `SavedStateHandle` is
a small bundle of plain values (strings, numbers, booleans, lists of strings) that Android
keeps across that. Write the state into it on every change, and read it back when the
ViewModel is created:

```kotlin
private fun change(transform: (FirstRunUiState) -> FirstRunUiState) {
    val new = transform(_state.value)
    _state.value = new
    savedStateHandle[KEY_STEP] = new.step.name
    savedStateHandle[KEY_NAMES] = ArrayList(new.names) // A Bundle can hold an ArrayList, not any List.
```
(Simplified: two more keys and the closing brace are left out.) Keep it small: ids and
choices, not data that storage can give back. The ViewModel gets its handle from a factory
calling `createSavedStateHandle()`. See
[FirstRunViewModel.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/firstrun/FirstRunViewModel.kt).

### `rememberSaveable`
`remember` keeps a value across redraws. `rememberSaveable` also keeps it across rotation
and process death, by putting it in the same kind of bundle. It suits small UI-only state
that has no ViewModel, such as whether a date picker is open:

```kotlin
var picking by rememberSaveable { mutableStateOf(false) }
```
See [ConfirmStep.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/matchday/ConfirmStep.kt).

### A custom test runner
Instrumented tests are started by a **test runner**, named in the build file. A custom one
can change how the app starts under test. TeamBayes's swaps in a test `Application` whose
database lives in memory, so no test can touch the phone's real data:

```kotlin
class TeamBayesTestRunner : AndroidJUnitRunner() {
    override fun newApplication(classLoader: ClassLoader, className: String, context: Context): Application =
        super.newApplication(classLoader, TestTeamBayesApplication::class.java.name, context)
}
```
See [TeamBayesTestRunner.kt](../app/src/androidTest/kotlin/io/github/valnrys/teambayes/TeamBayesTestRunner.kt).

### Which tests run where
Room and SQLite need Android, so tests of the real database are **instrumented tests**: they
run on a phone or emulator, each on a fresh in-memory database. Everything above storage,
such as the ViewModels and the result rules, runs as **JVM tests** on the laptop against
in-memory fakes, in seconds.

```kotlin
db = Room.inMemoryDatabaseBuilder(context, TeamBayesDatabase::class.java)
    .setDriver(BundledSQLiteDriver())
    .build()
```
An in-memory database disappears when it's closed, so each test starts empty. See
[DatabaseTestSupport.kt](../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/DatabaseTestSupport.kt).

## Milestone 4: players, history and rankings

This milestone adds a bottom bar with four tabs and three screens that look at, and tidy,
the group's results. The full tour is in
[walkthrough/04-players-history-rankings.md](walkthrough/04-players-history-rankings.md).

### Tabs without a navigation library
Android has a library for moving between screens (Navigation Compose), with routes and a
back stack. For four tabs and one request between them, an enum and a small class of rules
do the job, and the rules can be tested on the laptop like any other code:

```kotlin
fun openPlayer(playerId: String) {
    returnTab = tab.takeIf { it != Tab.PLAYERS }
    openPlayerRequest = playerId
    tab = Tab.PLAYERS
}
```
The class holds Compose state (`mutableStateOf`), so the screen redraws when a value
changes. A library earns its place once there are real back stacks: deep links, or screens
several levels deep. See [AppShell.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt).

### `SaveableStateHolder` for tabs
Compose forgets a screen's `remember` values the moment the screen leaves the display, so
switching tabs would reset every scroll position. A `SaveableStateHolder` is a shelf that
puts a screen's `rememberSaveable` values away when it leaves and hands them back when it
returns. Each tab gets its own slot, named by a key:

```kotlin
val tabStates = rememberSaveableStateHolder()
tabStates.SaveableStateProvider(tab.name) {
    when (tab) { /* ...the tab's screen... */ }
}
```
(Simplified: the `when` is cut short.) It is a different tool from a ViewModel: the holder
keeps small UI values such as a scroll position; the ViewModel keeps the screen's data. See
[AppShell.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt).

### Activity-scoped ViewModels
A ViewModel lives as long as its **owner**. Asked for from inside a screen's composable
with plain `viewModel(...)`, the owner is the nearest one, which here is the activity. So
all four tabs' ViewModels live as long as the app is open, whichever tab shows. That is
what keeps a half-typed name, or an edit in progress, while you look at another tab:

```kotlin
viewModel: PlayersViewModel = viewModel(factory = PlayersViewModel.factory(container)),
```
A ViewModel that lived only while its tab was on screen would lose all of that. See
[PlayersRoute.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersRoute.kt)
and [AppShell.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt).

### Insets under a bottom bar
The system bars take space at the top and bottom of the screen, and the keyboard takes
more. Compose calls these **insets**. With a bottom bar, the bar handles the bottom inset
and then tells the content it has been dealt with, so each tab's own `Scaffold` adds only
what is left (the status bar, and the keyboard's excess):

```kotlin
Box(
    modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .consumeWindowInsets(innerPadding),
)
```
`WindowInsets.isImeVisible` says whether the keyboard is up, so the bar can hide while you
type. See [AppShell.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt).

### `listSaver`
`rememberSaveable` can keep any value that fits in a bundle. For your own class, you give
it a **saver**: how to turn the class into a list of simple values, and back. `listSaver`
makes that a few lines:

```kotlin
val Saver = listSaver<AppNavigation, String?>(
    save = { listOf(it.tab.name, it.openPlayerRequest, it.returnTab?.name, it.showPlayerListRequest.toString()) },
    restore = { (tab, request, returnTab, showList) ->
        AppNavigation(Tab.valueOf(tab!!), request, returnTab?.let(Tab::valueOf), showList.toBoolean())
    },
)
```
Everything is written as text, which any bundle can hold. See
[AppShell.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt).

### `BackHandler` order
`BackHandler(enabled = ...) { ... }` says "I want the back gesture while I'm on". If
several are on at once, the **most recently registered** one wins. So the app's own
handler ("go to Match day") is registered first, before any tab is drawn, and each tab's
handler, being newer, gets the gesture first while its inner page is open:

```kotlin
// Declared before the tabs, so a tab's own BackHandler is newer and gets the gesture first.
BackHandler(enabled = navigation.handlesBack, onBack = navigation::back)
```
A handler only exists while its screen is in the composition, so a tab that isn't showing
can't take the gesture. See [AppShell.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt).

### `combine` and flow consistency
`combine(a, b)` makes a flow of pairs, one new pair whenever either input changes. The trap
is that two database queries report their own changes separately, so for a moment the pair
can hold a new answer from one query and a stale one from the other. Here, a game could
still name a player who had just been deleted. The fix is to check the pair is consistent
and skip it if not; the matching pair arrives a moment later:

```kotlin
combine(playerRepository.players, gameRepository.finalGames, ::Snapshot).filter { it.fitsTogether() }
```
`::Snapshot` passes the constructor as the function that builds each pair. See
[Ratings.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/data/Ratings.kt).

### `flatMapLatest`
Sometimes the flow you want depends on a value that changes: here, the record of
whichever player's page is open. `flatMapLatest` turns each new value into a flow, and
when the value changes it drops the old flow and starts the new one, so you never listen
to a player who is no longer open:

```kotlin
val detail = openId.flatMapLatest { id ->
    if (id == null) flowOf(null) else combine(ratingsRepository.standings, ratingsRepository.ratingHistory(id)) { standings, history -> /* ... */ }
}
```
(Simplified: the lambda's body is cut short.) It needs `@OptIn(ExperimentalCoroutinesApi::class)`.
`mapLatest` is the same idea for a suspending step: match day's done step re-reads its
game whenever the game list changes, and a newer change cancels a read still working, so an
out-of-date result can't land last.
See [PlayersViewModel.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersViewModel.kt).

### Retrying a flow with `retryWhen`
A flow that throws ends for good. For a screen that watches storage for as long as the app
runs, that turns one bad read into a dead tab. `retryWhen` runs code when the flow fails
and decides whether to collect it again; here it reports the failure, waits, and doubles the
wait each time up to 30 seconds:

```kotlin
onEach { failedTries = 0 }.retryWhen { cause, _ ->
    if (cause is CancellationException) return@retryWhen false
    onFailure(cause, failedTries)
    delay((FIRST_RETRY_DELAY_MS shl failedTries.coerceAtMost(5).toInt()).coerceAtMost(MAX_RETRY_DELAY_MS))
    failedTries++
    true
}
```
Cancellation is never retried: it means the screen has gone. Tell the user, too: a
snackbar that fades leaves "No games yet" on screen, which wrongly says the data has gone,
so each screen keeps a `failed` flag that shows "Couldn't load… Trying again…" until a read
works. If a step inside the flow can fail (match day's done step working out Skill
changes), show what you do have, then **retry in place** with the same growing pause
(`retryDelayMs`, shared with `keepWatching`): waiting inside the suspending step means a
newer edit, a delete or leaving the screen cancels the wait at once, which a wait in the
outer watcher can't promise. Don't return an empty result as if it had worked: that hides
the failure. See [KeepWatching.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/data/KeepWatching.kt).

### One-off messages and snackbars
A snackbar message held in state has two traps. The same message twice in a row looks like
no change, so the second never shows. And a message still held when you leave the tab
shows again when you come back. The cure is to give every message its own **id**, show it
from a `LaunchedEffect`, and report it shown in a `finally`, which runs however the effect
ends (timed out, swiped, or cancelled by leaving the tab):

```kotlin
try {
    val result = host.showSnackbar(message = text, actionLabel = actionLabel, duration = ...)
    if (result == SnackbarResult.ActionPerformed) onAction(notice)
} finally {
    onShown(notice.id)
}
```
(Simplified: the duration is cut short; the real `finally` also skips reporting when the
activity is only being rotated, because the same screen comes straight back and should
show the message again, Undo button and all.) The ViewModel clears only the notice with
that id, so a newer message isn't wiped by an older one finishing. See
[Notice.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/ui/Notice.kt).

### Drawing with `Canvas`
`Canvas` gives you a drawing area and a function to draw into it, in pixels, with no chart
library. You work out where each point goes, build a `Path`, and draw:

```kotlin
fun x(i: Int) = plotLeft + plotWidth * i / (points.size - 1)
fun y(skill: Int) = plotTop + plotHeight * (top - skill) / (top - bottom)
// ...
drawPath(path, line, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
```
(Simplified: the loop that builds the path is left out.) `2.dp.toPx()` converts density-
independent units to pixels on this phone. Text inside a canvas is drawn with a
`TextMeasurer`, which measures it first so the plot can leave room. Rankings' form marks
(circle, square, ring) are tiny canvases too. See
[RatingChart.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/players/RatingChart.kt) and
[RankingsScreen.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/rankings/RankingsScreen.kt).

### Semantics for a chart and a card
A picture has no text, so TalkBack has nothing to read. Give the whole chart one spoken
summary and hide its parts, so nothing is read twice:

```kotlin
.clearAndSetSemantics { contentDescription = summary },
```
The same tool turns a Rankings card, made of a dozen pieces, into one sentence and one
button ("Rank 1. Ottoline. Skill 351…"). `Modifier.semantics(mergeDescendants = true)` is
the gentler version: it joins the pieces instead of replacing them. A `liveRegion` makes
TalkBack speak a line whenever it changes, which is how History's edit page announces the
new result after a goal. See
[RatingChart.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/players/RatingChart.kt) and
[RankingsScreen.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/rankings/RankingsScreen.kt).

### `SavedStateHandle` for an edit in progress
Milestone 3 used the handle for a match day. An edit form has more parts, but the idea is
the same: write each part of the draft under its own key, and rebuild the draft from the
keys on restart. Lists of pairs become two matching lists, and a date becomes its day
number:

```kotlin
handle[KEY_DAY] = draft.date.toEpochDay()
handle[KEY_GOAL_IDS] = ArrayList(draft.goals.keys)
handle[KEY_GOAL_COUNTS] = ArrayList(draft.goals.values)
```
(Simplified: the other keys are left out.) "Is an edit open?" is just "is there a game id
in the handle". Names are never saved: they come back from storage. See
[SavedEdit.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/history/SavedEdit.kt).

### A date picker speaks UTC
Material's `DatePicker` reads and reports a day as milliseconds at midnight **UTC**,
whatever the phone's time zone. Convert with UTC, or in a zone west of Greenwich the
picker shows the day before:

```kotlin
private fun LocalDate.toUtcMidnightMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
```
The picker can also be told which days to offer (`SelectableDates`), which is how History
refuses a day after today. See
[GameEditPage.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/history/GameEditPage.kt).

### A clock that follows the phone's zone
`Clock.systemDefaultZone()` reads the time zone once, when it's made. A ViewModel lives as
long as the app, so a clock made that way would keep the zone the app started in, and after
a flight "today" would be worked out in the old one. A `Clock` is an abstract class, so you
can write one that asks each time:

```kotlin
object PhoneClock : Clock() {
    override fun getZone(): ZoneId = ZoneId.systemDefault()
    override fun instant(): Instant = Instant.now()
    // ...
}
```
(Simplified: `millis` and `withZone` are left out.) Tests pass a fixed clock instead, which
is why the ViewModels take a `Clock` rather than calling the system directly. See
[PhoneClock.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/data/PhoneClock.kt).

### Keeping a field above the keyboard
Three things decide whether a text field behaves on a phone: one setting in the manifest (with list padding to match), and two small pieces of code in the list.

**How the window reacts to the keyboard.** `android:windowSoftInputMode="adjustResize"` on
the activity in the manifest tells Android to make the space the app lays out in *smaller*
when the keyboard opens. Compose reads that as an inset, so a list with its inset padding
outside it simply gets shorter. The other mode, `adjustPan`, slides the whole window up,
which pushed a list under the status bar and hid the buttons below a field.

**Focus only from a tap.** A field that calls `focusRequester.requestFocus()` in a
`LaunchedEffect(Unit)` grabs focus every time it appears, including when you come back to
the tab, and the keyboard pops up by itself. Instead the tap records "focus this field
next" in plain `remember`ed state (not saved, so rotation doesn't repeat it), the field
asks once when it sees its own key, and the request is cleared:

```kotlin
LaunchedEffect(asked) {
    if (asked) { focus.requestFocus(); done() }
}
```
(Simplified: the surrounding class is left out.) To drop focus when a screen leaves, use
`DisposableEffect(Unit) { onDispose { focusManager.clearFocus(force = true) } }`: `onDispose`
runs when the composable leaves the screen, and clearing focus takes the keyboard with it.

**Bring the whole group into view.** A focused field scrolls only itself into view, which
left the Cancel and Add buttons under it hidden behind the keyboard. A
`BringIntoViewRequester` on the *group* asks for all of it. The keyboard opens over several
frames, so the effect is keyed on its height and the group's own height, and scrolls when
focus arrives or either one *grows*, never when one shrinks (closing the keyboard leaves
the field focused, and someone who scrolled up shouldn't be pulled back):

```kotlin
val keyboardHeight = WindowInsets.ime.getBottom(LocalDensity.current)
LaunchedEffect(focused, keyboardHeight, height) {
    val grew = shouldBringIntoView(last, focused, keyboardHeight, height)
    // ...remember what was seen, before scrolling: the next frame can cancel the scroll
    if (grew) requester.bringIntoView()
}
```
(Simplified: `focused` comes from `onFocusChanged` and `height` from `onSizeChanged`.) Keeping
the decision in a plain function made it testable on the laptop. See
[PlayerList.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayerList.kt).

### Lint and the newest API you can't use yet
The app supports Android 8 (API 26), but the build compiles against a much newer SDK, so
the compiler happily accepts a call that only exists on API 34. `LocalDate.EPOCH` is one:
it compiled, and would crash on an older phone. Android Studio's lint has a `NewApi` check
that flags exactly this, and `./gradlew check` runs lint, so the build caught it where the
compiler didn't. The fix is the older spelling, `LocalDate.of(1970, 1, 1)`. The lesson: a
green compile says nothing about older phones; run `check`, not only the tests.

## Milestone 5: backup and import

This milestone gets the group's history off the phone and back on: a backup file, a
restore, and a laptop tool that brings in the original web version's games. Most of what
was new here is about *files*: how to ask for one, how to read one you don't trust, and
how to write one you can promise to read again.

### The system file picker instead of a permission
The old way to save a file was to ask for storage permission, then write wherever you
liked. The app asks for no permission at all (the build's permission check would fail if
it did). Instead it asks Android to open its own file picker: the organiser chooses the
place (the phone, a memory card, a drive app), and the picker hands the app access to that
*one* file for that one use. Two contracts do it, `CreateDocument` for "save as" and
`OpenDocument` for "open":

```kotlin
val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(BACKUP_MIME)) { uri ->
    viewModel.backUpTo(uri?.toString())
}
val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    viewModel.restoreFrom(uri?.toString())
}
```
(Simplified: the `BACKUP_MIME` and the launch calls are in the same file.) The answer is a
`content://` address, or `null` if the organiser backed out, so the ViewModel must treat
`null` as "cancelled", not as a failure. Reading and writing go through the
`ContentResolver`; the app keeps the address as plain text so the ViewModel can be tested
on the laptop with files in memory. Two small surprises: `"wt"` (write and *truncate*)
matters, or saving over a longer file leaves the old tail behind; and a cloud drive may
hand over a pipe that can't be cut to length, so that step is allowed to fail quietly.
See [BackupScreen.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupScreen.kt)
and [BackupDocuments.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupDocuments.kt).

### Reading a file you don't trust
A backup file can be damaged, cut short, edited by hand, or from a newer app. So the reader
is strict, and it checks *everything* before anything in the database changes. Three
layers, each refusing with one plain sentence:

1. **Bytes.** The read itself is capped, so a huge or endless file can't fill memory, and
   the text must be strict UTF-8 (malformed bytes are refused, not swapped for `?`):

   ```kotlin
   val wanted = minOf(buffer.size.toLong(), maxBytes - total + 1).toInt()
   val read = input.read(buffer, 0, wanted)
   if (read < 0) return out.toByteArray()
   total += read
   if (total > maxBytes) return null
   ```
   (Simplified: the setup lines are left out.) Never ask for more than one byte past the
   limit, and you know the answer is "too big" without having held the whole file.
2. **Syntax.** Next, a strict JSON check.
3. **Meaning.** Only then the rules about players, games, ids, names and dates.

Why a separate syntax check when the JSON library is right there? Because the library is
*forgiving*. Its tree reader keeps the last of two equal keys and accepts bare words like
`NaN`. For a config file that's friendly; for a backup it means a damaged file can quietly
read as something else. So `isStrictJson` runs first, one loop with no recursion, and
refuses what RFC 8259 refuses, plus a repeated key and a lone surrogate:

```kotlin
if (!open[open.size - 1]!!.add(key)) return false   // a key repeated in one object
```
(Simplified: that is the one line in `key()` that does it; the rest of the checker walks the
text character by character.) The lesson is general: a library's convenience is a decision
someone else made about what is acceptable. If the rules matter, write them down in code you
can read and test. See
[StrictJson.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/StrictJson.kt)
and [ReadLimited.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/ReadLimited.kt).

### Deterministic output and bit-exact doubles
The same data should always write the *same bytes*. That makes the file easy to diff, easy to
test (compare text, not objects) and lets a Python tool and the phone agree on a layout.
Getting there means removing every choice the writer could make differently: players and
games in a fixed order, keys in a fixed order, every time in UTC with exactly three
millisecond digits, and the printer written by hand (about forty lines) rather than
trusting a pretty-printer's layout:

```kotlin
private val utcFormat: DateTimeFormatter =
    DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)
```
Numbers are the subtle part. A player's starting skill is a `Double`, and the restore must
give back the *same bits*, or a replayed rating could differ in the last place. Kotlin's
`Double.toString` prints the shortest text that reads back to exactly the same value, so
`put("startingMu", startingMu)` is enough, and the test compares bits, not "close enough":

```kotlin
assertEquals("seed $seed", a.startingMu.toRawBits(), b.startingMu.toRawBits())
```
`Locale.ROOT` appears because a phone's language must never change digits or separators in a
file. See [BackupCodec.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupCodec.kt).

### A Room migration that adds a column with a default
Games gained a `source` column (`app` or `import`). Every game already on a phone must keep
working, so the migration is one line of SQL:

```kotlin
val MIGRATION_1_2: Migration = object : Migration(1, 2) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE games ADD COLUMN source TEXT NOT NULL DEFAULT 'app'")
    }
}
```
`NOT NULL DEFAULT 'app'` is what makes it safe: SQLite fills the new column for every
existing row, so no row has to be rewritten and the table isn't rebuilt. The entity repeats
the default (`@ColumnInfo(defaultValue = "'app'")`) so the schema Room expects matches the
schema the migration makes, and the exported `2.json` is committed next to `1.json`. The
migration test seeds version-1 rows (including one shaped like an import) and checks they come
through intact. Milestone 3's migration harness does the rest. See
[TeamBayesDatabase.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/data/db/TeamBayesDatabase.kt).

### Replace everything in one transaction, and why a safety copy makes that safe
A restore deletes every player and game, then inserts the backup's. Done as a group of
separate steps, a failure in the middle would leave a phone with half a history. Done inside
one write transaction, it either all happens or none of it does:

```kotlin
database.withWriteTransaction {
    if (games.getPending() != null) throw PendingGameBlocksRestoreException()
    games.deleteAll()      // the cascade takes the appearances, freeing the players
    players.deleteAll()
    players.insertAll(snapshot.players.map { it.toEntity() })
    games.insertGames(snapshot.games.map { it.toEntity() })
    games.insertAppearances(snapshot.games.flatMap { it.toAppearanceEntities() })
}
```
(Simplified: the mapping helpers are not shown.) The order matters: games first, because a
player who has played can't be deleted.

A transaction protects against a *failed* restore. It can't protect against a *successful
restore of the wrong file*. So just before replacing, the phone's current data is written as
a backup file of its own, and the page offers "Undo restore". Writing that copy safely is its own small lesson: write to a
temporary file, force it onto the disk, then rename it into place. A rename is all or
nothing, so a crash leaves no copy or a whole one, never half a file:

```kotlin
FileOutputStream(temp).use { out ->
    out.write(json.toByteArray(Charsets.UTF_8))
    out.fd.sync()
}
if (!temp.renameTo(file)) throw IOException("Couldn't move the safety copy into place")
```
If the copy can't be made, the restore doesn't start. "Replace" is only acceptable because
"undo" exists. (Keeping that promise took a second rule, in the next entry.) See
[BackupRepository](../app/src/main/kotlin/io/github/valnrys/teambayes/data/Backup.kt) and
[SafetyCopy.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt).

### Checking your own output before you write it
The picker creates the file the moment the organiser taps Save. If the app then found it
couldn't write a good backup, an empty file would already be sitting in their drive. So the
order is reversed: make the bytes, *read them back with the same reader a restore uses*, and
only if that passes open the picker.

```kotlin
val stamp = maxOf(exportedAt, latestTime(snapshot))
val bytes = encode(snapshot, stamp, zone, exportedBy).toByteArray(Charsets.UTF_8)
return when (val check = decodeBytes(bytes, stamp)) {
    is DecodeResult.Ok -> ExportResult.Ready(bytes, check.summary)
    is DecodeResult.Invalid -> ExportResult.Refused(check.problem)
}
```
(`stamp` is the later of the phone's clock and the newest time in the data, so the file is
never dated before its own games. More on that in the entry about writers and readers.)
The bytes that were checked are the bytes written. This also catches things the database
allows but a backup can't hold (a name no screen can type, more than 99 goals), and says so
in the words a restore would use. The promise the
app can make is a strong one: *a backup it writes is a backup it will restore*. See
[BackupCodec.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupCodec.kt)
and [BackupViewModel.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt).

### An undo is only as good as its copy
The safety copy is the only record of what was on the phone before a restore. The first
version saved a new copy over the old one each time. So: restore file A (copy 1 holds the
original data), change your mind, restore file B (copy 2 now holds *A's* data and copy 1 is
gone), tap "Undo", and the phone goes back to A. The original was lost, and nothing said so.

The fix is two layers, because either alone has a gap. The copy itself refuses to be
written over, and the ViewModel refuses a restore while one is kept:

```kotlin
suspend fun save(json: String, restoring: String? = null): Unit = withContext(io) {
    if (file.exists()) throw IOException("A safety copy is already kept")
    // ... write the note, then a temporary file, sync, rename
}
```
(Simplified: the folder check, the note and the clean-up are left out. `restoring` is the
fingerprint described in a later entry.) The page switches "Restore
from a file" off and says why. The ViewModel checks again when the file is picked and again
at the final "yes", inside a `Mutex` that every copy operation shares, because the question
can be minutes old and "Keep restored data" could have run in between. Two smaller rules
follow from the same idea: a failed restore deletes only the copy *it* made, and an undo
deletes its copy only *after* its replace has committed.

The second half of the lesson came from the reviews that followed. Even with those rules,
the page could still be wrong, because the answer to "is a copy kept?" was read in several
places and at different moments. The offer on screen came from one read, the disabled
Restore button from another, and a restore's own check from a third. Between any two reads
another screen, or the start-up code, could act. Three habits fixed it:

1. **One source of truth for state the UI and the rules both read.** `SafetyCopy.status()` is
   the only answer to "is a copy kept?", and both the button and the block follow it. If the
   disk can't say, the answer is "kept", so the offer still shows.
2. **Every read that feeds a decision happens inside the lock.** The lock lives on the
   `SafetyCopy` object, and the app builds exactly one, so every ViewModel and the start-up
   check share it. A small helper runs each step holding it and publishes the new `status()`
   to the page before letting go:

```kotlin
private suspend fun <T> withCopy(block: suspend () -> T): T = safety.lock.withLock {
    val result = block()
    val status = withContext(io) { safety.status() }
    _state.update {
        it.copy(copyKept = status.kept, undoSince = status.savedAt.takeIf { status.kept }, copyKind = status.kind)
    }
    result
}
```
   (Simplified: the type of the state is left out.) That one update is the *only* change to
   the page made inside the lock. The block works out what to show and returns it (a
   `Step`: an outcome, or a question to ask), and one more update after the lock is let go
   applies it, so an outcome never appears next to an out-of-date offer. The same rule covers a question that
   has been waiting: at the "yes", the restore checks again that the phone still holds the
   numbers of players and games it described, and an undo checks that the copy still holds
   what it described. If not, they ask again rather than act.
3. **Write the invariants down.** The ViewModel's comment now lists the copy's two states,
   the four ways it can stop existing, and the rules that always hold. The next person to
   touch it can check a change against that list instead of rediscovering it. A test per
   line of the list, some of them running two ViewModels on separate test dispatchers to
   make the interleaving real, keeps it honest.

See [SafetyCopy.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt)
and [BackupViewModel.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt).

### State that must survive the process lives on disk
Everything above assumed the app keeps running. It doesn't have to: Android can kill the
process at any moment, and on some versions Back on the last screen clears a ViewModel half
way through its work. So "is this copy an undo?" can't be a variable. It's a small note
file beside the copy, written before the risky step and cleared after it. Anything the app
can't vouch for (a note it can't read, or one left by work that never said how it ended)
fails towards the harmless action: the copy is offered only for removal. The rule the code
keeps is *being wrong can cost an undo, never a game*. See
[SafetyCopy.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt).

### When a guard is written before the step, a crash in between must be provable
A note saying "restoring" is written before the replace and cleared after it, so a crash in
between leaves it behind. But then the app can't tell "the replace never ran" from "it ran and
the app died before clearing the note". Guessing the safe way (never offer an undo) loses
real undos. So the note carries a fingerprint, a SHA-256 of the data in its backup form with
no date or app name, and the next start compares it with the phone:

```kotlin
val under = interrupted() ?: return false
if (BackupCodec.fingerprint(phone) == under.fingerprint) markUndo()
```
(Simplified: the surrounding checks are left out.) Same data always gives the same hash, so a
match proves where the step got to, and a game played meanwhile changes the hash and proves
nothing. See [SafetyCopy.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/backup/SafetyCopy.kt) (`forgetIfNothingToUndo`) and [BackupCodec.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupCodec.kt).

### A written safety argument gets reviewed like code
"Can't" usually means "almost never, and here is what it costs". The argument that the
fingerprint check is safe was wrong at first: hand edits could bring the phone back to the
noted data. Review found it, and the comments and `decisions.md` now say so honestly: the
worst case is an offered undo that re-adds what those edits removed, a surprise and never a
lost game. Write the cost next to the claim, and let someone try to break it.

### A writer must accept what its reader accepts
A strict reader and a separate writer can drift apart, and a user finds out at the worst
time. Here the reader refuses a game dated more than a day after the file's own export time.
The writer first stamped the file with the phone's clock. So a phone whose clock had been put
back, or that had restored a file from a phone with a fast clock, produced a file its own
reader refused: "Couldn't back up". And because the safety copy is a backup too, it couldn't
keep a copy, so it couldn't restore anything either. The phone was locked out.

The fix is to stamp the file with the later of the clock and the latest time in the data, so
the writer can never produce something the reader would call "from the future":

```kotlin
val stamp = maxOf(exportedAt, latestTime(snapshot))
val bytes = encode(snapshot, stamp, zone, exportedBy).toByteArray(Charsets.UTF_8)
return when (val check = decodeBytes(bytes, stamp)) { /* ... */ }
```
(Simplified: the result handling is cut.) The test that would have caught it is a property
test over the reader's own rule: whatever the repository holds either exports to a file that
restores, or is refused for a reason that is not a date. If a row really can't be held (over
99 goals, say), the restore question says so and asks "Replace anyway?" rather than leaving
the phone unable to restore anything. See
[BackupCodec.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/data/backup/BackupCodec.kt)
and [BackupExportTest.kt](../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupExportTest.kt).

### Property and fuzz tests
Example tests check the cases you thought of. Two other kinds check the ones you didn't.

A **property test** states something that must hold for *every* input, then tries hundreds of
random ones. Here: for any valid snapshot, writing it and reading it back gives the same data,
bit for bit, and writing that again gives the same text. `RandomSnapshots(seed)` builds valid
snapshots with awkward names (accents, emoji, a combining mark, spaces) and odd numbers (`-0.0`, any bit
pattern between 0 and 50). The seed is the trick: a failure says `seed 137`, and that
seed rebuilds exactly the same input.

```kotlin
repeat(300) { seed ->
    val original = RandomSnapshots(seed).snapshot()
    val text = BackupCodec.encode(original, NOW, LONDON, "TeamBayes property test")
    // ...decode it, then compare with canonical(original), bits included
}
```
(Simplified: the comparisons are cut.) A **fuzz test** goes the other way: take a valid file
and damage it (flip a byte, cut it short, swap two values for `NaN`, `null`, `1e400`), four
thousand times. The promise is not "it refuses": some damage is harmless. It is "it never
throws, and anything it accepts still obeys every rule", which the test re-checks *without
using the reader's own code*. Testing a checker with the checker proves nothing. See
[RandomSnapshots.kt](../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/RandomSnapshots.kt)
and [BackupFuzzTest.kt](../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupFuzzTest.kt).

### Golden files, and a contract with another language
Some tests compare against a file that is committed next to the code: a **golden file**.
`BackupGoldenTest` reads `expected-backup.json`, which the Python converter wrote from an
invented dump of the web version's data, and checks the phone reads it and writes it back in
the same layout, line for line. Because two programs (Kotlin and Python) must agree on a
format, the file *is* the contract, and each side tests against it: the Python test checks
the converter still produces that file, and the Kotlin tests check the phone reads it.
`WebImportContractTest` goes one step further and replays the file's games, checking the
ratings against numbers an independent openskill library produced. The rule written in the
test's comment is worth keeping: if a number is off, the Kotlin is wrong; don't loosen the
tolerance or edit the fixture. Test files live in `src/test/resources` and are read with
`javaClass.getResource(...)`. See
[BackupGoldenTest.kt](../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/BackupGoldenTest.kt)
and [WebImportContractTest.kt](../app/src/test/kotlin/io/github/valnrys/teambayes/data/backup/WebImportContractTest.kt).

### Testing against the real database when two rules must agree
The database's unique index on names ignores case for A to Z only; the repository (and so
the backup reader) also folds É and é, or Σ and σ. The safety argument is a chain: *any two names
the index calls the same, the reader also calls the same*, so a file the reader accepts can
never be refused half-way through a restore. That is a claim about SQLite's behaviour, which
laptop tests can't check, so `BackupNameRulesTest` runs on the real SQLite in an instrumented
test, with names differing only by case outside A to Z, by spaces, and by Unicode form, and
300 random lists of awkward names. When a safety property depends on a library you don't
control, test it where that library really runs. See
[BackupNameRulesTest.kt](../app/src/androidTest/kotlin/io/github/valnrys/teambayes/data/BackupNameRulesTest.kt).

### Keeping a list's scroll position with a state holder
The Players tab now shows one of three things: the list, a player's page, or the Back up &
restore page. Without care the list would go back to the top each time you visited another
page, because its scroll state is forgotten when it leaves the screen. The same tool the
tabs use (`SaveableStateHolder`, above) works one level down. Each page gets a key, and the
list's state is put away under "list" while another page shows:

```kotlin
val pages = rememberSaveableStateHolder()
when {
    state.detailOpen -> pages.SaveableStateProvider("detail") { PlayerDetailPage(/* ... */) }
    else -> pages.SaveableStateProvider("list") { PlayerList(/* ... */) }
}
```
(Simplified: the arguments are cut. The shell keeps a second holder one level up, with a
"backup" slot beside "players", so the same trick covers the Back up & restore page.) The holder keeps small
UI values; the ViewModel still keeps the data. See
[PlayersRoute.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/players/PlayersRoute.kt)
and [AppShell.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/AppShell.kt).

## Milestone 6: release

This milestone turns the app into something Google Play can take. Most of what was new is
about *builds*: how a build for the public differs from one for a developer, how to sign it
without the key ever touching a public repo, and how to make sure a rule that guards
the release stops only the release. A few lessons here are about trust: trusting a green
result, a name that isn't really a stored value, and a command line.

### A release build is a different build
Gradle builds the app in **build types**. `debug` is what you run while you write the
code. `release` is what you publish, and it is set apart in one block:

```kotlin
release {
    isMinifyEnabled = true        // R8 removes unused code and renames the rest
    isShrinkResources = true      // unused images, strings and layouts go too
    isDebuggable = false
    proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    if (hasSigningKey) signingConfig = signingConfigs.getByName("release")
}
```
(Simplified: comments are cut.) The release APK comes out at about 7.2 MB against about
19 MB for debug. The price is that things which were fine in debug can break only here, so
a release build must be *run*, not just compiled: see the smoke test in
[docs/release.md](release.md). See
[build.gradle.kts](../app/build.gradle.kts).

### Checking a rule when it matters, not when Gradle starts
Gradle reads every build file first ("configuration") and only then runs the tasks you
asked for. A check written straight into the build file runs on *every* command: a typo in
a key file, or an unplugged drive holding the keystore, would then stop `./gradlew test`
and even Android Studio's project sync. So the signing checks wait until Gradle has worked
out which tasks will run, and fire only if one of them packages a release:

```kotlin
gradle.taskGraph.whenReady {
    val paths = allTasks.map { it.path }.toSet()
    val packagesRelease = paths.any { it == ":app:packageRelease" || it == ":app:assembleRelease" /* … */ }
    if (packagesRelease) {
        signingProblem()?.let { throw GradleException(it) }
    }
}
```
(Simplified: the bundle check and the other task names are cut.) The same moment is early
enough to stop a bundle *before* anything compiles. The one check that is cheap and must
never be skipped, "no signing details inside the repo's own property files", does run at
configuration. The rule of thumb: an expensive or environment-dependent check belongs where
the task that needs it is in the plan. See
[build.gradle.kts](../app/build.gradle.kts).

### A password on a command line is a password in the history
Gradle would happily take `-Pteambayes.signing.storePassword=…`. But what you type is saved
in the shell's history file, and the process list shows a running command's arguments to
other users and programs. The build reads them as ordinary Gradle properties, so it can't stop a `-P`. The release guide
tells the owner to keep them only in the user-level `~/.gradle/gradle.properties`, which is
outside every project, and the build refuses to run if it finds them in the project's own
`gradle.properties` or `local.properties`. It reads
those files the way Gradle does, with a byte-order mark skipped and `\u0074`-style escapes
decoded, so an escape can't hide one. The build's own error messages never print the keystore path either,
because it holds the computer's user name and error text is often pasted into shared logs.
(The Android Gradle Plugin's own wrong-password error does print it, so that one is not to
be pasted anywhere; the release checklist says so.)
`.gitignore` also blocks the usual key file types, as a second net. The decision is in
[decisions.md](decisions.md#release-signing-keys-are-read-from-gradle-properties-never-stored-in-the-repo).
See [build.gradle.kts](../app/build.gradle.kts).

### A shrinker can rename your enums
R8 renames classes, methods and enum constants to short names, and removes what nothing
reaches. That is safe for code that calls things directly, and fatal for anything that
looks a name up as *text*. The app's enums were the risk: three of them were stored in the
database (and in backup files) as `name.lowercase()`, so the stored text followed a Kotlin
name. Rename the constant, by hand or by R8, and every old row stops reading back. So each
stored value now has a written table:

```kotlin
internal fun Selection.toCode(): String = when (this) {
    Selection.GENERATED -> "generated"
    Selection.EDITED -> "edited"
    Selection.MANUAL -> "manual"
    Selection.UNKNOWN -> "unknown"
}
```
The strings are exactly the ones already stored, so no migration was needed. `CodeStringsTest` pins the text of every code (selection, source, team, winner in the
database and in the backup file, and the two game statuses) and reads back the ones whose
reader isn't private (selection, source, the database's winner), and says what a failure means: fix the code, not
the test, because changing a stored string needs a migration and a file version. The rule
that falls out: **a name in the code is not a storage format.** Saved screen state (which
tab, which step) still uses names as text, because it only has to survive a rotation or Android
closing the app, never an upgrade; the one enum that was saved as an object, `AppScreen`,
now goes through a `Saver` as text like the rest. The result: the app needed no keep
rules at all. See [Mapping.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/data/Mapping.kt),
[CodeStringsTest.kt](../app/src/test/kotlin/io/github/valnrys/teambayes/data/CodeStringsTest.kt)
and [proguard-rules.pro](../app/proguard-rules.pro).

### A version name is a string, a version code is a promise
Google Play rejects an upload unless its `versionCode` is higher than every earlier one,
and a phone refuses to install a lower code over a higher one. So the code is worked out
from the name, and the rules are made so two promises hold: two names never share a code,
and a later version never gets a lower one.

```kotlin
val code = major * 10_000 + minor * 100 + patch
```
For that to be true the name must be exactly three plain numbers (no leading zeros), minor
and patch must stay under 100, and the result must fit Play's limit. A test walks a grid of
versions and checks the codes strictly rise. See
[AppVersion.kt](../buildSrc/src/main/kotlin/AppVersion.kt) and
[AppVersionTest.kt](../engine/src/test/kotlin/buildlogic/AppVersionTest.kt).

### Count what actually ran
The version rule lives in `buildSrc`, a folder of build code that has no tests of its own,
and is tested from the engine module, which does. The engine's build copies that one file
into its own build folder and makes only the copy a test source, so the *very file the
build uses* is tested:

```kotlin
val copyAppVersionForTest = tasks.register<Sync>("copyAppVersionForTest") {
    from("../buildSrc/src/main/kotlin/AppVersion.kt")
    into(layout.buildDirectory.dir("generated/appversion/kotlin"))
}
```
The lesson is not the copy but how to trust it. A green result proves something only if the
test really ran against the real code. Here that was shown by breaking the function (letting
code 0 through) and watching the test fail, and the total was *counted* (698 tests in the
app and engine, matching what the build reported) rather than assumed from a passing
task. If a number you expected doesn't appear, the test didn't run. See
[build.gradle.kts](../engine/build.gradle.kts) and
[decisions.md](decisions.md#version-names-are-strict-and-the-check-is-tested).

### An upgrade test installs the old build first
Shrunk code can open a database fine on a fresh install and still fail on one an older build
made, because the old file goes through a migration the fresh one never sees. So before a
release: install the *previous* signed build, make data (players, a finished game, an
unfinished game with a goal), install the new build over it with `adb install -r`, and check
it is all still there. It is the first step of the checklist's smoke test, before the clean
install and the walk through the app, because it must be done first: Android won't put an older version over a
newer one, so it can't be done afterwards without uninstalling. It needs two local APKs
signed by the same key. The decision, and what it found for version 0.1.0, is in
[decisions.md](decisions.md#every-release-gets-an-upgrade-test), and the steps are in
[docs/release.md](release.md).

### A signature mismatch means uninstall, and uninstalling deletes the data
Android only installs an update signed by the same key as the app already there. The copy
installed with Gradle on a developer's phone and the one Google Play delivers are signed
with different keys, so one can't be put over the other. The only way is to uninstall, and
**uninstalling deletes every player and game on the phone.** That is why the release
checklist has a warning box at the very top (back up to a file, check the file on a spare
device, *then* uninstall), why the README repeats it, and why the backup page now says when
an unfinished game isn't in the file. See [docs/release.md](release.md) and
[BackupViewModel.kt](../app/src/main/kotlin/io/github/valnrys/teambayes/backup/BackupViewModel.kt).

### Guards that always run
The permission guard only ran when something packaged a build, so
`./gradlew check` could pass while a forbidden permission sat in the test APK. The fix is
to make `check` depend on all three guard tasks (debug app, release app and the debug
test APK), so the one command people run before committing runs them all:

```kotlin
tasks.named("check") { dependsOn(verify) }
```
See [build.gradle.kts](../app/build.gradle.kts) and
[decisions.md](decisions.md#check-runs-every-permission-guard).
