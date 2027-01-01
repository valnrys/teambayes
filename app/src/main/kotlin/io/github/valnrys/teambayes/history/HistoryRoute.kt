package io.github.valnrys.teambayes.history

import android.icu.text.DateFormat
import android.icu.util.TimeZone
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.valnrys.teambayes.AppContainer
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.data.Team
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.matchday.Badge
import io.github.valnrys.teambayes.matchday.HintText
import io.github.valnrys.teambayes.matchday.MinTouchTarget
import io.github.valnrys.teambayes.matchday.ProblemText
import io.github.valnrys.teambayes.matchday.StepHeading
import io.github.valnrys.teambayes.ui.NoticeEffect
import io.github.valnrys.teambayes.ui.theme.TeamBayesShapes
import io.github.valnrys.teambayes.ui.theme.TeamBayesTheme
import io.github.valnrys.teambayes.ui.theme.TeamBayesTypography
import io.github.valnrys.teambayes.ui.theme.teamBayesColors
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Date
import java.util.Locale

/** The card's width, divided by the font scale, below which the two line-ups stack. */
private val SideBySideMinWidth = 260.dp

/** Lets tests find the list of games. */
internal const val HISTORY_LIST_TAG = "history-list"

/** Lets tests find the edit page's scrolling body. */
internal const val HISTORY_EDIT_TAG = "history-edit"

/**
 * The History tab: every final game, newest first, with its date, result, score and
 * line-ups, and a way to edit or delete one.
 *
 * The signature is fixed: the app shell calls it. A trailing parameter with a default,
 * such as the screen's ViewModel, may be added.
 *
 * @param container the app's repositories: `gameRepository` for the games and their
 *   edits, `playerRepository.players` for names (inactive players included).
 * @param onOpenPlayer opens a player's detail page on the Players tab. Back from there
 *   returns here.
 */
@Composable
fun HistoryRoute(
    container: AppContainer,
    onOpenPlayer: (playerId: String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: HistoryViewModel = viewModel(factory = HistoryViewModel.factory(container)),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    HistoryScreen(state = state, actions = viewModel, onOpenPlayer = onOpenPlayer, modifier = modifier)
}

/**
 * Everything History can ask for. [HistoryViewModel] does the real work; previews pass
 * [NoHistoryActions].
 */
interface HistoryActions {
    fun openEdit(gameId: String)
    fun back()
    fun confirmDiscard()
    fun dismissDiscard()
    fun refreshToday()
    fun setDate(date: LocalDate)
    fun movePlayer(playerId: String)
    fun removePlayer(playerId: String)
    fun startAdding(team: Team)
    fun cancelAdding()
    fun addPlayer(playerId: String)
    fun changeGoals(playerId: String, change: Int)
    fun toggleAdjustScore()
    fun setTypedScore(team: Team, text: String)
    fun setUnrecordedWinner(winner: Outcome)
    fun addFinalScore()
    fun removeScore()
    fun save()
    fun askDelete()
    fun dismissDelete()
    fun confirmDelete()
    fun noticeShown(id: Long)
}

/** Every action does nothing: for previews. */
internal object NoHistoryActions : HistoryActions {
    override fun openEdit(gameId: String) = Unit
    override fun back() = Unit
    override fun confirmDiscard() = Unit
    override fun dismissDiscard() = Unit
    override fun refreshToday() = Unit
    override fun setDate(date: LocalDate) = Unit
    override fun movePlayer(playerId: String) = Unit
    override fun removePlayer(playerId: String) = Unit
    override fun startAdding(team: Team) = Unit
    override fun cancelAdding() = Unit
    override fun addPlayer(playerId: String) = Unit
    override fun changeGoals(playerId: String, change: Int) = Unit
    override fun toggleAdjustScore() = Unit
    override fun setTypedScore(team: Team, text: String) = Unit
    override fun setUnrecordedWinner(winner: Outcome) = Unit
    override fun addFinalScore() = Unit
    override fun removeScore() = Unit
    override fun save() = Unit
    override fun askDelete() = Unit
    override fun dismissDelete() = Unit
    override fun confirmDelete() = Unit
    override fun noticeShown(id: Long) = Unit
}

/**
 * The list, or the edit page while a game is open, with the snackbar and the dialogs on
 * top. Stateless: it draws [state] and reports taps through [actions].
 */
@Composable
fun HistoryScreen(
    state: HistoryUiState,
    actions: HistoryActions,
    onOpenPlayer: (playerId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Back closes the edit page (asking first if there are changes). On the list it's off,
    // so the shell's own back (to Match day) still works.
    BackHandler(enabled = state.editing != null, onBack = actions::back)

    val snackbarHostState = remember { SnackbarHostState() }
    // Shows each new notice once, even if the organiser switches tab while it's up.
    NoticeEffect(state.notice, snackbarHostState, actions::noticeShown)

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        if (state.loading) return@Scaffold
        val editing = state.editing
        if (editing == null) {
            GameList(state, actions, onOpenPlayer, innerPadding)
        } else {
            EditPage(state, editing, actions, innerPadding)
        }
    }

    val editing = state.editing
    if (editing?.addingTo != null) {
        AddPlayerDialog(state, editing, actions)
    }
    if (state.discardPrompt) {
        ConfirmDialog(
            message = stringResource(R.string.discard_edits),
            confirmText = stringResource(R.string.discard),
            onConfirm = actions::confirmDiscard,
            onCancel = actions::dismissDiscard,
        )
    }
    if (state.deletePrompt) {
        ConfirmDialog(
            title = stringResource(R.string.history_delete_title),
            message = stringResource(R.string.history_delete_message),
            confirmText = stringResource(R.string.history_delete_confirm),
            onConfirm = actions::confirmDelete,
            onCancel = actions::dismissDelete,
        )
    }
}

/**
 * A question with Cancel and a red confirm button, as "Discard your edits?" is on match
 * day (whose own dialog is private, so this is a copy). A standard Material dialog, so
 * TalkBack announces it, and back or tapping outside counts as Cancel.
 */
@Composable
private fun ConfirmDialog(
    message: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    title: String? = null,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = title?.let { { Text(it) } },
        text = { Text(message, style = MaterialTheme.typography.bodyLarge) },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(confirmText, color = MaterialTheme.teamBayesColors.red) }
        },
    )
}

// ---------------------------------------------------------------------------------------
// The list
// ---------------------------------------------------------------------------------------

@Composable
private fun GameList(
    state: HistoryUiState,
    actions: HistoryActions,
    onOpenPlayer: (String) -> Unit,
    contentPadding: PaddingValues,
) {
    LazyColumn(
        // Every inset is padding outside the list, not inside it: at the top so cards
        // scroll out of sight below the clock rather than behind it, at the sides for a
        // camera cutout in landscape, and at the bottom for the phone's navigation bar,
        // the same way as the Players list.
        modifier = Modifier
            .padding(contentPadding)
            .testTag(HISTORY_LIST_TAG)
            .fillMaxWidth(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 16.dp,
            bottom = 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { StepHeading(stringResource(R.string.history_title)) }
        // A failed read isn't "no games": say what's wrong instead, until a read works.
        if (state.failed) {
            item { ProblemText(R.string.history_load_failed) }
        } else if (state.games.isEmpty()) {
            item { HintText(stringResource(R.string.history_empty)) }
        }
        items(state.games, key = { it.id }) { game ->
            GameCard(game, onOpenPlayer = onOpenPlayer, onEdit = { actions.openEdit(game.id) })
        }
    }
}

/** A day such as "Sat 14 Nov 2026": weekday, day, short month, year, in the phone's language. */
internal fun formatCardDate(date: LocalDate, locale: Locale): String {
    // ICU formats for the locale's own calendar and can't be handed a pattern java.time
    // rejects; the day goes in as midnight UTC and is read in UTC, so no zone shifts it.
    return try {
        val format = DateFormat.getInstanceForSkeleton("EEEdMMMyyyy", locale)
        format.timeZone = TimeZone.getTimeZone("UTC")
        format.format(Date(date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()))
    } catch (e: RuntimeException) {
        date.toString()
    }
}

/** The result badge's wording and colour. */
@Composable
private fun Outcome.badgeText(): String = stringResource(
    when (this) {
        Outcome.A_WINS -> R.string.result_bibs_won
        Outcome.B_WINS -> R.string.result_non_bibs_won
        Outcome.DRAW -> R.string.result_draw
    },
)

/**
 * One finished game: date and result badge, the score, and the two line-ups. Tapping a
 * name opens that player; "Edit" opens the game. Those are separate targets so that neither
 * is hit by accident.
 */
@Composable
private fun GameCard(game: HistoryGame, onOpenPlayer: (String) -> Unit, onEdit: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val date = remember(game.date, locale) { formatCardDate(game.date, locale) }
    val badgeColor = if (game.outcome == Outcome.DRAW) MaterialTheme.teamBayesColors.amber else MaterialTheme.colorScheme.primary
    Card(
        shape = TeamBayesShapes.card,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(date, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Badge(game.outcome.badgeText(), badgeColor)
            }
            ScoreLine(game)
            // Side by side needs the card's inside to be at least SideBySideMinWidth wide for
            // both columns together, scaled up with the text size: the width is divided by the
            // font scale before comparing. Narrower (a narrow phone, or big text) and they
            // stack, as the record step's goal lists do.
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val fontScale = LocalDensity.current.fontScale
                if (maxWidth / fontScale >= SideBySideMinWidth) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        LineupColumn(R.string.bibs, game.teamA, onOpenPlayer, Modifier.weight(1f))
                        LineupColumn(R.string.non_bibs, game.teamB, onOpenPlayer, Modifier.weight(1f))
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        LineupColumn(R.string.bibs, game.teamA, onOpenPlayer, Modifier.fillMaxWidth())
                        LineupColumn(R.string.non_bibs, game.teamB, onOpenPlayer, Modifier.fillMaxWidth())
                    }
                }
            }
            val editLabel = stringResource(R.string.history_edit_for, date)
            TextButton(
                onClick = onEdit,
                modifier = Modifier
                    .align(Alignment.End)
                    .heightIn(min = MinTouchTarget)
                    .semantics { contentDescription = editLabel },
            ) { Text(stringResource(R.string.history_edit)) }
        }
    }
}

/**
 * The score, or "Score not recorded" for an imported game that has only a winner, with an
 * "Imported" label after it for a game that came in from the web version. It wraps onto a
 * second line rather than squeeze at large text sizes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScoreLine(game: HistoryGame) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        val score = game.score
        if (score != null) {
            Text(stringResource(R.string.score_line, score.a, score.b), style = TeamBayesTypography.numbersLarge)
        } else {
            Text(
                stringResource(R.string.score_not_recorded),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (game.imported) {
            Badge(stringResource(R.string.history_imported), MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun LineupColumn(label: Int, players: List<HistoryPlayer>, onOpenPlayer: (String) -> Unit, modifier: Modifier) {
    Column(modifier = modifier) {
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        if (players.isEmpty()) Text(stringResource(R.string.empty_column))
        players.forEach { player -> LineupRow(player, onOpenPlayer) }
    }
}

/** A name, with "⚽ 2" beside anyone who scored. The whole row is one 48 dp tap that opens the player. */
@Composable
private fun LineupRow(player: HistoryPlayer, onOpenPlayer: (String) -> Unit) {
    val name = player.name.ifBlank { stringResource(R.string.history_unknown_player) }
    val openLabel = stringResource(R.string.history_open_player, name)
    val spoken = if (player.goals > 0) pluralStringResource(R.plurals.goal_count, player.goals, name, player.goals) else name
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouchTarget)
            .clickable(onClickLabel = openLabel, role = Role.Button) { onOpenPlayer(player.id) }
            .semantics(mergeDescendants = true) { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            name,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (player.goals > 0) {
            Text(
                stringResource(R.string.history_goals_badge, player.goals),
                style = TeamBayesTypography.numbers.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize),
            )
        }
    }
}

// ---------------------------------------------------------------------------------------
// Previews
// ---------------------------------------------------------------------------------------

@Preview(showBackground = true, name = "History list")
@Composable
private fun HistoryPreview() {
    fun p(id: String, name: String, goals: Int = 0) = HistoryPlayer(id, name, goals)
    TeamBayesTheme {
        HistoryScreen(
            state = HistoryUiState(
                loading = false,
                games = listOf(
                    HistoryGame(
                        "g1", LocalDate.of(2026, 11, 14), Outcome.A_WINS, Score(2, 1),
                        listOf(p("1", "Ottoline", 2), p("2", "Bramwell")),
                        listOf(p("3", "Zephyra", 1), p("4", "Kazimir")),
                    ),
                    HistoryGame(
                        "g0", LocalDate.of(2026, 5, 14), Outcome.B_WINS, score = null,
                        teamA = listOf(p("1", "Ottoline"), p("2", "Bramwell")),
                        teamB = listOf(p("3", "Zephyra", 1), p("4", "Kazimir")),
                        imported = true,
                    ),
                ),
            ),
            actions = NoHistoryActions,
            onOpenPlayer = {},
        )
    }
}
