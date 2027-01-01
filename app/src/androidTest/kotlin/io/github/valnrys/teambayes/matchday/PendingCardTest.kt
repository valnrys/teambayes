package io.github.valnrys.teambayes.matchday

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.valnrys.teambayes.data.PendingGame
import io.github.valnrys.teambayes.data.PlayerGoals
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.ui.theme.TeamBayesTheme
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The "Unfinished match day" card on the roster, drawn from a state the test controls, so
 * the order in which storage answers can be acted out exactly.
 */
@RunWith(AndroidJUnit4::class)
class PendingCardTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val players = SamplePlayers.all.sortedBy { it.name.lowercase() }

    private val pending = PendingGame(
        id = "pending-1",
        playedAt = 0L,
        createdAt = 0L,
        selection = Selection.MANUAL,
        teamA = listOf(PlayerGoals(players[0].id, 1)),
        teamB = listOf(PlayerGoals(players[1].id, 0)),
        scoreOverride = null,
    )

    /**
     * On a cold start the roster and the pending game are read separately, and either can
     * answer first. If the roster wins, the card arrives after the list is already on
     * screen, and must still show at the top rather than land just above it, out of sight.
     */
    @Test
    fun cardArrivingAfterTheRosterStillShowsAtTheTop() {
        var state by mutableStateOf(MatchDayUiState(players = players))
        composeRule.setContent { TeamBayesTheme { MatchDayScreen(state, NoActions) } }
        composeRule.onNodeWithText("Who's playing?").assertIsDisplayed()

        state = state.copy(pendingGame = pending, pendingGameDate = LocalDate.of(2026, 5, 2))

        composeRule.onNodeWithText("Unfinished match day").assertIsDisplayed()
        composeRule.onNodeWithText("Who's playing?").assertIsDisplayed()
    }

    /** The usual order: the pending game is known before the roster is first drawn. */
    @Test
    fun cardKnownBeforeTheRosterShowsAtTheTop() {
        val state = MatchDayUiState(players = players, pendingGame = pending, pendingGameDate = LocalDate.of(2026, 5, 2))
        composeRule.setContent { TeamBayesTheme { MatchDayScreen(state, NoActions) } }
        composeRule.onNodeWithText("Unfinished match day").assertIsDisplayed()
    }
}
