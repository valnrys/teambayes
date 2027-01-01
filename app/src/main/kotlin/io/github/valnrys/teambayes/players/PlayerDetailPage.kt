package io.github.valnrys.teambayes.players

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.data.PlayerRatingHistory
import io.github.valnrys.teambayes.data.PlayerStanding
import io.github.valnrys.teambayes.data.RatingHistoryPoint
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.engine.EngineConfig
import io.github.valnrys.teambayes.engine.Rating
import io.github.valnrys.teambayes.data.skillOf
import io.github.valnrys.teambayes.matchday.Badge
import io.github.valnrys.teambayes.matchday.HintText
import io.github.valnrys.teambayes.matchday.MinTouchTarget
import io.github.valnrys.teambayes.matchday.ProblemText
import io.github.valnrys.teambayes.matchday.StepHeading
import io.github.valnrys.teambayes.ui.theme.SectionLabel
import io.github.valnrys.teambayes.ui.theme.TeamBayesShapes
import io.github.valnrys.teambayes.ui.theme.TeamBayesTheme
import io.github.valnrys.teambayes.ui.theme.TeamBayesTypography
import java.time.ZoneId

/** Lets tests find the detail page. */
internal const val PLAYER_DETAIL_TAG = "player-detail"

/**
 * One player's page: a back button ("← Players", or the tab it came from), their name,
 * record, and rating history.
 *
 * Copied from the web version except that there's no Elo box (this app has one rating
 * model). A player with no games gets the web's "Not enough games yet for a full rating
 * record." in place of the stats. A player who has played gets a short note that they
 * can be deactivated but not deleted, since the list hides the bin for them.
 *
 * @param backLabel the back button's words: "← Players", or "← Rankings" / "← History"
 *   when the page was opened from that tab and back returns there.
 * @param onBack the back button (and the system back gesture, handled by the Route).
 * @param zone the time zone to read game days in.
 */
@Composable
internal fun PlayerDetailPage(
    state: PlayersUiState,
    contentPadding: PaddingValues,
    backLabel: String,
    onBack: () -> Unit,
    zone: ZoneId = ZoneId.systemDefault(),
) {
    val detail = state.detail
    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag(PLAYER_DETAIL_TAG)
            // Insets outside the scroll, so the page never scrolls behind the status bar.
            .padding(contentPadding)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = onBack, modifier = Modifier.heightIn(min = MinTouchTarget)) {
            Text(backLabel, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // Reading storage keeps failing: say so, rather than "Loading…" for ever.
        if (state.failed) ProblemText(R.string.players_load_failed)
        if (detail == null) {
            // Loading; the player is known to exist (otherwise the ViewModel would have left).
            if (!state.failed) HintText(stringResource(R.string.players_detail_loading))
            return@Column
        }
        val standing = detail.standing
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StepHeading(standing.player.name, modifier = Modifier.weight(1f, fill = false))
            if (!standing.player.active) Badge(stringResource(R.string.players_inactive), MaterialTheme.colorScheme.onSurfaceVariant)
        }

        if (standing.gamesPlayed == 0) {
            HintText(stringResource(R.string.players_no_record))
        } else {
            StatGrid(standing)
        }
        if (!state.canDelete(standing.player.id)) {
            HintText(stringResource(R.string.players_has_played_hint, standing.player.name))
        }

        SectionLabel(
            stringResource(R.string.players_chart_heading),
            modifier = Modifier.padding(top = 8.dp).semantics { heading() },
        )
        val points = detail.history?.let(::chartPoints).orEmpty()
        if (points.size < 2) {
            HintText(stringResource(R.string.players_chart_empty))
        } else {
            RatingChart(points = points, zone = zone)
            HintText(stringResource(R.string.players_chart_caption))
        }
    }
}

/** The four stat boxes, two by two so each stays readable at large font sizes. */
@Composable
private fun StatGrid(standing: PlayerStanding) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatBox(stringResource(R.string.players_stat_skill), standing.skill.toString(), Modifier.weight(1f))
            StatBox(
                stringResource(R.string.players_stat_record),
                stringResource(R.string.players_stat_record_value, standing.wins, standing.draws, standing.losses),
                Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatBox(stringResource(R.string.players_stat_goals), standing.goals.toString(), Modifier.weight(1f))
            StatBox(stringResource(R.string.players_stat_games), standing.gamesPlayed.toString(), Modifier.weight(1f))
        }
    }
}

/** One stat: a big mono number over its label. Read as one phrase, "Skill: 312". */
@Composable
private fun StatBox(label: String, value: String, modifier: Modifier = Modifier) {
    val spoken = stringResource(R.string.players_stat_description, label, value)
    Surface(
        shape = TeamBayesShapes.card,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = spoken },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp, horizontal = 8.dp)
                .clearAndSetSemantics { },
        ) {
            Text(value, style = TeamBayesTypography.numbers, color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center)
            SectionLabel(label)
        }
    }
}

/**
 * What the chart plots: their **starting** rating first, then their Skill after each game.
 *
 * Deliberate divergence from the web version, which plots games only (everyone started
 * equal there). Here the starting skill is a real choice made on "Where do they fit?",
 * so it's the honest left edge, and it means a player with one game already has a line.
 * It is not exactly a "game", so its label is "Start" rather than a date.
 */
internal fun chartPoints(history: PlayerRatingHistory): List<ChartPoint> =
    listOf(ChartPoint(skillOf(history.starting), playedAt = null)) +
        history.points.map { ChartPoint(it.skill, it.playedAt) }

/** One dot on the chart; [playedAt] is `null` for the starting point. */
internal data class ChartPoint(val skill: Int, val playedAt: Long?)

@Preview(showBackground = true, name = "Player detail")
@Composable
private fun PlayerDetailPreview() {
    val player = StoredPlayer("p1", "Ottoline", active = true, startingMu = 25.0, createdAt = 0)
    val start = Rating(25.0, EngineConfig.SIGMA0)
    val points = listOf(0.0, 1.0, 0.5, 2.0, 2.5).mapIndexed { i, bump ->
        RatingHistoryPoint("g$i", 1_700_000_000_000L + i * 7 * 86_400_000L, Rating(25.0 + bump, 6.0 - i * 0.5))
    }
    val standing = PlayerStanding(player, points.last().rating, points.last().skill, 5, 3, 1, 1, 4, emptyList())
    TeamBayesTheme {
        PlayersScreen(
            state = PlayersUiState(
                loading = false,
                players = listOf(player),
                openId = "p1",
                detail = PlayerDetail(standing, PlayerRatingHistory("p1", start, points)),
            ),
            actions = NoPlayersActions,
        )
    }
}
