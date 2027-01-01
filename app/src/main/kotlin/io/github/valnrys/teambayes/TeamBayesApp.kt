package io.github.valnrys.teambayes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import io.github.valnrys.teambayes.backup.BackupRoute
import io.github.valnrys.teambayes.firstrun.FirstRunRoute
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The app's top-level screens. */
enum class AppScreen {
    /** No players stored yet: add and rank them. */
    FIRST_RUN,

    /** Everything else: the tabs (Match day, Rankings, Players, History). See [AppShell]. */
    MAIN,
}

/**
 * The saved text for the choice of screen: the constant's name, or "" while it is still
 * undecided. Saved as text like every other saved value here, so the bundle never holds an
 * enum object (whose class R8 may rename).
 */
internal fun AppScreen?.toSavedText(): String = this?.name ?: ""

/** Reads [toSavedText] back; anything unknown gives `null`, which decides again from storage. */
internal fun appScreenFromSavedText(text: String): AppScreen? = AppScreen.entries.firstOrNull { it.name == text }

private val AppScreenSaver = Saver<AppScreen?, String>(
    save = { it.toSavedText() },
    restore = { appScreenFromSavedText(it) },
)

/**
 * The whole app: first run if no players are stored yet, then the tabs ([AppShell]),
 * starting on Match day.
 *
 * **Why no Navigation library.** There are four tabs, each with at most one inner page
 * (a player's detail), and one request between them ("open this player"). One saved tab
 * value, a `SaveableStateHolder` per tab and a few lines of rules in [AppNavigation]
 * cover that, with nothing to learn and no new dependency. A library such as Navigation
 * Compose earns its place once there are real back stacks to manage: deep links, or
 * screens several levels deep. See docs/decisions.md, "Tabs without a navigation library".
 *
 * **How it decides.** The first time it is shown it reads the stored players once. It
 * doesn't keep watching them, so deleting every player on the Players tab can't flip the
 * app back to first run, and first run moves on only when it says it's
 * [done][FirstRunRoute]. The choice is kept with [rememberSaveable], so it survives
 * rotation and Android closing the app in the background. While the database answers (a
 * few milliseconds) nothing is drawn.
 *
 * @param container the app's shared database and repositories.
 */
@Composable
fun TeamBayesApp(container: AppContainer) {
    var screen by rememberSaveable(stateSaver = AppScreenSaver) { mutableStateOf<AppScreen?>(null) }
    // First run's "Restore from a backup" page is open.
    var restoring by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(container) {
        if (screen == null) {
            val anyPlayers = container.playerRepository.players.first().isNotEmpty()
            screen = if (anyPlayers) AppScreen.MAIN else AppScreen.FIRST_RUN
        }
    }
    when (screen) {
        AppScreen.FIRST_RUN -> if (restoring) {
            // Leaving it after a restore goes on to the tabs; otherwise back to adding players.
            BackupRoute(container = container, firstRun = true, onClose = {
                scope.launch {
                    if (runCatching { container.playerRepository.players.first().isNotEmpty() }.getOrDefault(false)) screen = AppScreen.MAIN
                    restoring = false
                }
            })
        } else {
            FirstRunRoute(
                repository = container.playerRepository,
                onDone = { screen = AppScreen.MAIN },
                onRestore = { restoring = true },
            )
        }
        AppScreen.MAIN -> AppShell(container)
        null -> Unit
    }
}
