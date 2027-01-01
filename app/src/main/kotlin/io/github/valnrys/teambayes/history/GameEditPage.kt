package io.github.valnrys.teambayes.history

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.data.Team
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.matchday.Badge
import io.github.valnrys.teambayes.matchday.ButtonRow
import io.github.valnrys.teambayes.matchday.GhostButton
import io.github.valnrys.teambayes.matchday.HintText
import io.github.valnrys.teambayes.matchday.MinTouchTarget
import io.github.valnrys.teambayes.matchday.PrimaryButton
import io.github.valnrys.teambayes.matchday.ProblemText
import io.github.valnrys.teambayes.matchday.StepHeading
import io.github.valnrys.teambayes.matchday.StepLayout
import io.github.valnrys.teambayes.ui.theme.SectionLabel
import io.github.valnrys.teambayes.ui.theme.TeamBayesShapes
import io.github.valnrys.teambayes.ui.theme.TeamBayesTheme
import io.github.valnrys.teambayes.ui.theme.TeamBayesTypography
import io.github.valnrys.teambayes.ui.theme.teamBayesColors
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The page for editing one finished game: the day, who played on which side, their goals
 * and the score. The layout follows match day's record step (the body scrolls, the buttons
 * are pinned at the foot), and the score and winner follow its rules: the score is the
 * goal tally unless "Adjust score" is on, and the winner follows the score.
 *
 * Divergence from the record step: the goal rows also carry "Move to …" and "Remove", since
 * here the line-ups can change too, and a result line replaces the three result tiles
 * (for a game with a score nothing on this page is a choice of winner, so three lit-up
 * tiles would only repeat it).
 *
 * A game whose score was never recorded (imported from the web version) has no score
 * boxes: the winner is chosen directly, goals count for scorers only, and "Add the final
 * score" gives it a score (see [UnrecordedScore]).
 */
@Composable
internal fun EditPage(state: HistoryUiState, session: EditSession, actions: HistoryActions, contentPadding: PaddingValues) {
    val draft = session.draft
    val problem = draft.problem(state.today)
    val names = state.names
    val canSave = problem == null && session.changed && !state.busy
    StepLayout(
        contentPadding = contentPadding,
        body = {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .testTag(HISTORY_EDIT_TAG)
                    .padding(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StepHeading(stringResource(R.string.history_edit_heading))
                // Reading storage keeps failing: names may show as unknown until it works.
                if (state.failed) ProblemText(R.string.history_load_failed)
                HintText(stringResource(R.string.history_recalc_note))
                DateRow(draft.date, state.today, enabled = !state.busy, onOpen = actions::refreshToday, onDateChange = actions::setDate)
                ResultLine(draft)
                if (draft.scoreRecorded) {
                    ScoreBoxes(draft, enabled = !state.busy, onType = actions::setTypedScore)
                    FilterChip(
                        selected = draft.adjusted,
                        onClick = actions::toggleAdjustScore,
                        enabled = !state.busy,
                        label = {
                            Text(
                                stringResource(if (draft.adjusted) R.string.adjust_score_on else R.string.adjust_score_off),
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = MinTouchTarget),
                    )
                    if (session.canRemoveScore) {
                        TextButton(
                            onClick = actions::removeScore,
                            enabled = !state.busy,
                            modifier = Modifier.heightIn(min = MinTouchTarget),
                        ) { Text(stringResource(R.string.history_remove_score)) }
                    }
                } else {
                    UnrecordedScore(draft, enabled = !state.busy, actions = actions)
                }
                SectionLabel(stringResource(R.string.goals_heading))
                TeamSection(Team.A, draft, names, !state.busy, actions)
                TeamSection(Team.B, draft, names, !state.busy, actions)
                // Rare and destructive, so it sits at the very end of the scroll rather than
                // taking pinned space from the players.
                OutlinedButton(
                    onClick = actions::askDelete,
                    enabled = !state.busy,
                    shape = TeamBayesShapes.button,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.teamBayesColors.red,
                        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = TeamBayesShapes.buttonMinHeight),
                ) { Text(stringResource(R.string.history_delete)) }
            }
        },
        footer = {
            ProblemText(problem?.message)
            // One compact row: everything else scrolls with the page.
            // Save's label is the longer: more of the width, so both fit side by side on a
            // 360dp phone at normal text size (they stack if they don't).
            ButtonRow(weights = listOf(1f, 1.6f)) {
                GhostButton(stringResource(R.string.back), onClick = actions::back, enabled = !state.busy)
                PrimaryButton(
                    text = stringResource(if (state.busy) R.string.saving else R.string.history_save),
                    onClick = actions::save,
                    enabled = canSave,
                )
            }
        },
    )
}

/**
 * The result in effect as one line, "Bibs won 2 – 1", or "Bibs won  Score not recorded". A
 * polite live region, so TalkBack speaks the new result whenever a goal or the winner
 * choice changes it.
 */
@Composable
private fun ResultLine(draft: GameDraft) {
    val result = draft.result
    val label = stringResource(result.winner.wonLabel())
    val spoken = if (draft.scoreRecorded) {
        stringResource(
            when (result.winner) {
                Outcome.A_WINS -> R.string.result_spoken_bibs
                Outcome.B_WINS -> R.string.result_spoken_non_bibs
                Outcome.DRAW -> R.string.result_spoken_draw
            },
            result.scoreA,
            result.scoreB,
        )
    } else {
        stringResource(R.string.history_result_spoken_unrecorded, label)
    }
    val color = if (result.winner == Outcome.DRAW) MaterialTheme.teamBayesColors.amber else MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics {
                contentDescription = spoken
                liveRegion = LiveRegionMode.Polite
            },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Badge(label, color)
        if (draft.scoreRecorded) {
            Text(stringResource(R.string.score_line, result.scoreA, result.scoreB), style = TeamBayesTypography.numbersLarge)
        } else {
            Text(
                stringResource(R.string.score_not_recorded),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "Bibs won", "Draw" or "Non-bibs won". */
private fun Outcome.wonLabel(): Int = when (this) {
    Outcome.A_WINS -> R.string.result_bibs_won
    Outcome.B_WINS -> R.string.result_non_bibs_won
    Outcome.DRAW -> R.string.result_draw
}

/**
 * In place of the score, for a game whose score was never recorded: the winner as a choice
 * of three (a radio group, so TalkBack says which is picked and the dot shows it without
 * colour), a line saying goals only count for scorers, and "Add the final score", which
 * turns this into an ordinary game whose winner follows the score.
 */
@Composable
private fun UnrecordedScore(draft: GameDraft, enabled: Boolean, actions: HistoryActions) {
    SectionLabel(stringResource(R.string.history_winner_heading), modifier = Modifier.semantics { heading() })
    Column(modifier = Modifier.fillMaxWidth().selectableGroup()) {
        listOf(Outcome.A_WINS, Outcome.DRAW, Outcome.B_WINS).forEach { outcome ->
            val selected = draft.unrecordedWinner == outcome
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MinTouchTarget)
                    .selectable(
                        selected = selected,
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { actions.setUnrecordedWinner(outcome) },
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RadioButton(selected = selected, onClick = null, enabled = enabled)
                Text(stringResource(outcome.wonLabel()), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
    HintText(stringResource(R.string.history_unrecorded_hint))
    OutlinedButton(
        onClick = actions::addFinalScore,
        enabled = enabled,
        shape = TeamBayesShapes.button,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouchTarget),
    ) { Text(stringResource(R.string.history_add_final_score), textAlign = TextAlign.Center) }
}

/** "Bibs score" and "Non-bibs score": the tally, typeable only while "Adjust score" is on. */
@Composable
private fun ScoreBoxes(draft: GameDraft, enabled: Boolean, onType: (Team, String) -> Unit) {
    val result = draft.result
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(
            Triple(Team.A, R.string.bibs_score, if (draft.adjusted) draft.typedA else result.scoreA.toString()),
            Triple(Team.B, R.string.non_bibs_score, if (draft.adjusted) draft.typedB else result.scoreB.toString()),
        ).forEach { (team, label, value) ->
            OutlinedTextField(
                value = value,
                onValueChange = { onType(team, it) },
                label = { Text(stringResource(label)) },
                enabled = draft.adjusted && enabled,
                singleLine = true,
                textStyle = TeamBayesTypography.numbers,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = if (team == Team.A) ImeAction.Next else ImeAction.Done,
                ),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** One side: a header with the head-count, a row per player, and "Add a player". */
@Composable
private fun TeamSection(team: Team, draft: GameDraft, names: Map<String, String>, enabled: Boolean, actions: HistoryActions) {
    val ids = if (team == Team.A) draft.teamA else draft.teamB
    val other = if (team == Team.A) R.string.non_bibs else R.string.bibs
    val sideName = stringResource(if (team == Team.A) R.string.bibs else R.string.non_bibs)
    val otherName = stringResource(other)
    val unknown = stringResource(R.string.history_unknown_player)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.history_team_heading, sideName, ids.size),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        if (ids.isEmpty()) Text(stringResource(R.string.empty_column), style = MaterialTheme.typography.bodyLarge)
        ids.sortedBy { names[it]?.lowercase() }.forEach { id ->
            val name = names[id]?.ifBlank { null } ?: unknown
            PlayerEditRow(
                name = name,
                goals = draft.goalsOf(id),
                otherSide = otherName,
                enabled = enabled,
                onGoals = { change -> actions.changeGoals(id, change) },
                onMove = { actions.movePlayer(id) },
                onRemove = { actions.removePlayer(id) },
            )
        }
        TextButton(
            onClick = { actions.startAdding(team) },
            enabled = enabled,
            modifier = Modifier.heightIn(min = MinTouchTarget),
        ) { Text(stringResource(R.string.history_add_player, sideName)) }
    }
}

/**
 * A player's name with the goal stepper (as on the record step: 48 dp "−" and "+", named
 * "Add a goal for Ottoline"), and under it "Move to …" and "Remove", each a 48 dp target
 * named for TalkBack with the player's name.
 */
@Composable
private fun PlayerEditRow(
    name: String,
    goals: Int,
    otherSide: String,
    enabled: Boolean,
    onGoals: (Int) -> Unit,
    onMove: () -> Unit,
    onRemove: () -> Unit,
) {
    val addLabel = stringResource(R.string.add_goal, name)
    val removeGoalLabel = stringResource(R.string.remove_goal, name)
    val spoken = pluralStringResource(R.plurals.goal_count, goals, name, goals)
    val moveLabel = stringResource(R.string.history_move_for, name, otherSide)
    val removeLabel = stringResource(R.string.history_remove_for, name)
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MinTouchTarget),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clearAndSetSemantics { contentDescription = spoken },
            )
            StepperButton("−", removeGoalLabel, enabled && goals > 0) { onGoals(-1) }
            Text(
                text = goals.toString(),
                style = TeamBayesTypography.numbers,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .widthIn(min = 24.dp)
                    .clearAndSetSemantics {},
            )
            StepperButton("+", addLabel, enabled) { onGoals(1) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
                onClick = onMove,
                enabled = enabled,
                modifier = Modifier
                    .heightIn(min = MinTouchTarget)
                    .semantics { contentDescription = moveLabel },
            ) { Text(stringResource(R.string.history_move, otherSide)) }
            TextButton(
                onClick = onRemove,
                enabled = enabled,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.teamBayesColors.red,
                    disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                ),
                modifier = Modifier
                    .heightIn(min = MinTouchTarget)
                    .semantics { contentDescription = removeLabel },
            ) { Text(stringResource(R.string.history_remove)) }
        }
    }
}

/** A square 48 dp "−" or "+" whose TalkBack name is [label] (a copy of the record step's private one). */
@Composable
private fun StepperButton(symbol: String, label: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedIconButton(
        onClick = onClick,
        enabled = enabled,
        shape = TeamBayesShapes.button,
        modifier = Modifier
            .size(MinTouchTarget)
            .semantics { contentDescription = label },
    ) {
        Text(symbol, style = MaterialTheme.typography.titleLarge, modifier = Modifier.clearAndSetSemantics {})
    }
}

/**
 * The list of stored players not already in the game, inactive ones marked, to add to the
 * side the list was opened for. Tapping one adds them and closes the list.
 */
@Composable
internal fun AddPlayerDialog(state: HistoryUiState, session: EditSession, actions: HistoryActions) {
    val team = session.addingTo ?: return
    val sideName = stringResource(if (team == Team.A) R.string.bibs else R.string.non_bibs)
    val candidates = state.players.filter { it.id !in session.draft.everyone }
    AlertDialog(
        onDismissRequest = actions::cancelAdding,
        title = { Text(stringResource(R.string.history_add_title, sideName)) },
        text = {
            if (candidates.isEmpty()) {
                Text(stringResource(R.string.history_add_none), style = MaterialTheme.typography.bodyLarge)
            } else {
                LazyColumn { items(candidates, key = { it.id }) { player -> CandidateRow(player, actions::addPlayer) } }
            }
        },
        confirmButton = { TextButton(onClick = actions::cancelAdding) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun CandidateRow(player: StoredPlayer, onAdd: (String) -> Unit) {
    val spoken = if (player.active) player.name else stringResource(R.string.history_add_choice_inactive, player.name)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouchTarget)
            .clickable(role = Role.Button) { onAdd(player.id) }
            .semantics(mergeDescendants = true) { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(player.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f, fill = false))
        if (!player.active) Text(stringResource(R.string.history_inactive), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---- date (a copy of the confirm step's private date row, with the same no-future rule) ----

/**
 * "Date" and the day, tapped to open Material's date picker. The picker speaks in
 * milliseconds at midnight UTC, so the day is converted with UTC, never the phone's zone,
 * or it could show the day before. Days after [today] can't be picked: games replay in
 * date order, so a future date would count after games really played before it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateRow(date: LocalDate, today: LocalDate, enabled: Boolean, onOpen: () -> Unit, onDateChange: (LocalDate) -> Unit) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val shown = remember(date) { date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) }
    val changeLabel = stringResource(R.string.change_date)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MinTouchTarget)
            .clickable(enabled = enabled, onClickLabel = changeLabel, role = Role.Button) {
                onOpen() // the picker must offer today's date as of now, not as of when the page opened
                picking = true
            },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.play_date), style = MaterialTheme.typography.bodyLarge)
        Text(shown, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
    }
    if (picking) {
        // Keyed on today: if midnight passes (or the date arrives a frame late) while the
        // picker is open, it starts again with the new limit rather than keep the old one.
        val pickerState = key(today) {
            rememberDatePickerState(
                initialSelectedDateMillis = date.toUtcMidnightMillis(),
                selectableDates = UpToToday(today),
            )
        }
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        pickerState.selectedDateMillis?.let { onDateChange(utcMidnightMillisToDate(it)) }
                        picking = false
                    },
                ) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(R.string.cancel)) } },
        ) {
            DatePicker(state = pickerState)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
private class UpToToday(private val today: LocalDate) : SelectableDates {
    override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis <= today.toUtcMidnightMillis()
    override fun isSelectableYear(year: Int): Boolean = year <= today.year
}

private fun LocalDate.toUtcMidnightMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun utcMidnightMillisToDate(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()

@Preview(showBackground = true, name = "Edit game")
@Composable
private fun EditPreview() {
    val draft = GameDraft(
        gameId = "g1",
        date = LocalDate.of(2026, 11, 14),
        teamA = listOf("1", "2"),
        teamB = listOf("3"),
        goals = mapOf("1" to 2, "3" to 1),
    )
    TeamBayesTheme {
        HistoryScreen(
            state = HistoryUiState(
                loading = false,
                today = LocalDate.of(2026, 11, 17),
                players = listOf(
                    StoredPlayer("1", "Ottoline", true, 25.0, 0),
                    StoredPlayer("2", "Bramwell", true, 25.0, 0),
                    StoredPlayer("3", "Zephyra", true, 25.0, 0),
                ),
                editing = EditSession(draft, draft.copy(goals = emptyMap())),
            ),
            actions = NoHistoryActions,
            onOpenPlayer = {},
        )
    }
}

@Preview(showBackground = true, name = "Edit a game whose score wasn't recorded", fontScale = 1.5f, widthDp = 360)
@Composable
private fun EditUnrecordedPreview() {
    val draft = GameDraft(
        gameId = "g0",
        date = LocalDate.of(2026, 5, 14),
        teamA = listOf("1", "2"),
        teamB = listOf("3"),
        goals = mapOf("1" to 1),
        unrecordedWinner = Outcome.A_WINS,
    )
    TeamBayesTheme {
        HistoryScreen(
            state = HistoryUiState(
                loading = false,
                today = LocalDate.of(2026, 11, 17),
                players = listOf(
                    StoredPlayer("1", "Ottoline", true, 25.0, 0),
                    StoredPlayer("2", "Bramwell", true, 25.0, 0),
                    StoredPlayer("3", "Zephyra", true, 25.0, 0),
                ),
                editing = EditSession(draft, draft),
            ),
            actions = NoHistoryActions,
            onOpenPlayer = {},
        )
    }
}
