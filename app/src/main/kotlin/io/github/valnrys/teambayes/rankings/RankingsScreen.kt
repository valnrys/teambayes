package io.github.valnrys.teambayes.rankings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.data.FormResult
import io.github.valnrys.teambayes.data.PlayerStanding
import io.github.valnrys.teambayes.matchday.HintText
import io.github.valnrys.teambayes.matchday.MinTouchTarget
import io.github.valnrys.teambayes.matchday.ProblemText
import io.github.valnrys.teambayes.matchday.StepHeading
import io.github.valnrys.teambayes.ui.theme.SectionLabel
import io.github.valnrys.teambayes.ui.theme.TeamBayesShapes
import io.github.valnrys.teambayes.ui.theme.TeamBayesTypography
import io.github.valnrys.teambayes.ui.theme.teamBayesColors

/** Test tags, prefixed with the screen as every resource name is. */
const val RANKINGS_EMPTY_TAG = "rankings_empty"
const val RANKINGS_ROW_TAG_PREFIX = "rankings_row_"
const val RANKINGS_PROVISIONAL_TAG_PREFIX = "rankings_provisional_"
const val RANKINGS_GOALS_NOTE_TAG = "rankings_goals_note"

/**
 * Rankings: the ranked table, then the Provisional shelf.
 *
 * **Layout (a deliberate change from the web table).** The web table has seven columns and
 * scrolls sideways below 520px. On a phone that hides columns, and at large font sizes even
 * the visible ones collide. So each player is a card instead: the top line holds rank, name
 * and Skill, the big facts; below it W-D-L, Goals, GP and Form sit in a wrapping row, each
 * with its own small label (standing in for the column headers). Nothing is cut off or
 * scrolled sideways, and the name may wrap onto two lines when text is large.
 *
 * Stateless: draws [state], reports a tap on a player through [onOpenPlayer].
 */
@Composable
fun RankingsScreen(
    state: RankingsUiState,
    onOpenPlayer: (playerId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The rank column is wide enough for "99" at the current text size, so names line up
    // once ranks reach 10. Measured once here, again only if density or font scale change.
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val rankWidth = remember(measurer, density) {
        with(density) { measurer.measure("99", TeamBayesTypography.numbers).size.width.toDp() }
    }
    Scaffold(modifier = modifier, contentWindowInsets = WindowInsets.safeDrawing) { innerPadding ->
        LazyColumn(
            modifier = Modifier.padding(innerPadding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { StepHeading(stringResource(R.string.rankings_title)) }
            if (state.ranked.isNotEmpty()) item { FormLegend() }
            if (state.failed) item { ProblemText(R.string.rankings_load_failed) }
            // While loading, show the heading alone: an "empty" message would be a lie.
            if (!state.loading && !state.failed && state.ranked.isEmpty()) {
                item { Box(Modifier.testTag(RANKINGS_EMPTY_TAG)) { HintText(stringResource(R.string.rankings_empty)) } }
            }
            items(state.ranked, key = { "ranked-" + it.standing.player.id }) { row ->
                RankedCard(row, rankWidth, onClick = { onOpenPlayer(row.standing.player.id) })
            }
            // Imported games with only a winner add nothing to Goals: say so, once, under the table.
            if (state.someScoresUnrecorded && state.ranked.isNotEmpty()) {
                item(key = "goals-note") {
                    Box(Modifier.testTag(RANKINGS_GOALS_NOTE_TAG)) { HintText(stringResource(R.string.rankings_goals_note)) }
                }
            }
            if (state.provisional.isNotEmpty()) {
                item {
                    SectionLabel(
                        stringResource(R.string.rankings_provisional),
                        modifier = Modifier
                            .padding(top = 16.dp)
                            .semantics { heading() },
                    )
                }
                items(state.provisional, key = { "prov-" + it.player.id }) { standing ->
                    ProvisionalCard(standing, onClick = { onOpenPlayer(standing.player.id) })
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RankedCard(row: RankedRow, rankWidth: Dp, onClick: () -> Unit) {
    val s = row.standing
    val formText = formDescription(s.form)
    val description = stringResource(
        R.string.rankings_row_description,
        row.rank, s.player.name, s.skill, s.wins, s.draws, s.losses, s.goals, s.gamesPlayed, formText,
    )
    val openLabel = stringResource(R.string.rankings_open_player)
    Surface(
        shape = TeamBayesShapes.card,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(RANKINGS_ROW_TAG_PREFIX + s.player.id)
            .clickable(onClickLabel = openLabel, role = Role.Button, onClick = onClick)
            // One spoken line per row; the visible pieces inside are hidden from TalkBack.
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                onClick(label = openLabel) { onClick(); true }
            },
    ) {
        Column(
            modifier = Modifier.heightIn(min = MinTouchTarget).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = row.rank.toString(),
                    style = TeamBayesTypography.numbers,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.End,
                    modifier = Modifier.widthIn(min = rankWidth),
                )
                Text(
                    text = s.player.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Labelled(stringResource(R.string.rankings_skill), s.skill.toString())
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Labelled(
                    stringResource(R.string.rankings_wdl),
                    stringResource(R.string.rankings_wdl_value, s.wins, s.draws, s.losses),
                )
                Labelled(stringResource(R.string.rankings_goals), s.goals.toString())
                Labelled(stringResource(R.string.rankings_games_played), s.gamesPlayed.toString())
                Column {
                    SectionLabel(stringResource(R.string.rankings_form))
                    FormStrip(s.form)
                }
            }
        }
    }
}

/** A small muted label over a number, standing in for a table column header. */
@Composable
private fun Labelled(label: String, value: String) {
    Column(horizontalAlignment = Alignment.Start) {
        SectionLabel(label)
        Text(value, style = TeamBayesTypography.numbers)
    }
}

@Composable
private fun ProvisionalCard(standing: PlayerStanding, onClick: () -> Unit) {
    val description = stringResource(
        R.string.rankings_provisional_row_description,
        standing.player.name, standing.gamesPlayed,
    )
    val openLabel = stringResource(R.string.rankings_open_player)
    // The web version fades this shelf with opacity; that fails contrast rules, so the
    // card is quieter (flatter colour, smaller text) but the text keeps full contrast.
    Surface(
        shape = TeamBayesShapes.card,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(RANKINGS_PROVISIONAL_TAG_PREFIX + standing.player.id)
            .clickable(onClickLabel = openLabel, role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                onClick(label = openLabel) { onClick(); true }
            },
    ) {
        Column(
            modifier = Modifier.heightIn(min = MinTouchTarget).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(standing.player.name, style = MaterialTheme.typography.bodyMedium, overflow = TextOverflow.Ellipsis)
            Text(
                stringResource(R.string.rankings_provisional_note, standing.gamesPlayed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Up to five marks, oldest left, newest right. Colour is never the only signal: a win is a
 * filled circle, a draw a filled square and a loss an empty ring, so the strip reads in
 * greyscale too. Hidden from TalkBack; the row's description spells the results out.
 */
@Composable
private fun FormStrip(form: List<FormResult>) {
    if (form.isEmpty()) {
        Text(stringResource(R.string.rankings_form_none), style = MaterialTheme.typography.bodyMedium)
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        form.forEach { FormMark(it) }
    }
}

/** One result's mark: a filled circle (win), a filled square (draw) or an empty ring (loss). */
@Composable
private fun FormMark(result: FormResult) {
    val colors = MaterialTheme.teamBayesColors
    val color: Color = when (result) {
        FormResult.WIN -> colors.green
        FormResult.DRAW -> colors.amber
        FormResult.LOSS -> colors.red
    }
    Canvas(Modifier.size(14.dp)) {
        when (result) {
            FormResult.WIN -> drawCircle(color)
            FormResult.DRAW -> drawRoundRect(color, cornerRadius = CornerRadius(2.dp.toPx()))
            FormResult.LOSS -> {
                val w = 2.dp.toPx()
                drawRoundRect(
                    color,
                    topLeft = Offset(w / 2, w / 2),
                    size = Size(size.width - w, size.height - w),
                    cornerRadius = CornerRadius(size.width),
                    style = Stroke(w),
                )
            }
        }
    }
}

/**
 * The key to the form marks, once under the heading: "● win ■ draw ○ loss". The web table
 * relies on colour alone; here the shapes differ too, and this says which is which. Hidden
 * from TalkBack, which hears each row's form as words.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FormLegend() {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clearAndSetSemantics { },
    ) {
        SectionLabel(stringResource(R.string.rankings_form))
        listOf(
            FormResult.WIN to R.string.rankings_form_win,
            FormResult.DRAW to R.string.rankings_form_draw,
            FormResult.LOSS to R.string.rankings_form_loss,
        ).forEach { (result, word) ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                FormMark(result)
                Text(stringResource(word), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** "Form, oldest first: win, draw, loss", or "Form: no games". */
@Composable
private fun formDescription(form: List<FormResult>): String {
    if (form.isEmpty()) return stringResource(R.string.rankings_form_description_none)
    val words = form.map {
        stringResource(
            when (it) {
                FormResult.WIN -> R.string.rankings_form_win
                FormResult.DRAW -> R.string.rankings_form_draw
                FormResult.LOSS -> R.string.rankings_form_loss
            },
        )
    }
    return stringResource(R.string.rankings_form_description, words.joinToString(", "))
}
