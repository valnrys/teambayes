package io.github.valnrys.teambayes.history

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.inMemoryContainer
import io.github.valnrys.teambayes.matchday.toPlayedAt
import io.github.valnrys.teambayes.ui.theme.TeamBayesTheme
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * History on a device or emulator, driven by visible text and TalkBack names.
 *
 * Each test gets the app's real repositories on a fresh in-memory database, holding four
 * invented players and one finished game: Ottoline (1 goal) and Bramwell beat Zephyra and
 * Kazimir, 1 – 0, on 14 November 2026.
 */
@RunWith(AndroidJUnit4::class)
class HistoryScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val gameDate = LocalDate.of(2026, 11, 14)
    private val shownDate = formatCardDate(gameDate, Locale.getDefault())

    private val container = inMemoryContainer()
    private lateinit var ids: Map<String, String>
    private val opened = mutableListOf<String>()

    init {
        runBlocking {
            container.playerRepository.addPlayersInOrder(listOf("Ottoline", "Bramwell", "Zephyra", "Kazimir"))
            ids = container.playerRepository.players.first().associate { it.name to it.id }
            val games = container.gameRepository
            games.savePending(
                playedAt = gameDate.toPlayedAt(ZoneId.systemDefault()),
                teamA = listOf(ids.getValue("Ottoline"), ids.getValue("Bramwell")),
                teamB = listOf(ids.getValue("Zephyra"), ids.getValue("Kazimir")),
                selection = Selection.GENERATED,
            )
            games.setGoals(ids.getValue("Ottoline"), 1)
            games.finalise(Outcome.A_WINS, 1, 0)
        }
    }

    @After
    fun closeDatabase() = container.database.close()

    private fun showScreen() {
        composeRule.setContent {
            TeamBayesTheme { HistoryRoute(container, onOpenPlayer = { opened += it }) }
        }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText(shownDate) or hasText("No finalised games yet.")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun storedGame() = runBlocking { container.gameRepository.finalGames.first() }

    @Test
    fun theListShowsTheGameAndOpensAPlayer() {
        showScreen()
        composeRule.onNodeWithText("History").assertExists()
        composeRule.onNodeWithText(shownDate).assertExists()
        composeRule.onNodeWithText("Bibs won", ignoreCase = true).assertExists()
        composeRule.onNodeWithText("1 – 0").assertExists()
        composeRule.onNodeWithText("Zephyra").assertExists()

        composeRule.onNodeWithText("Zephyra").performClick()
        assertEquals(listOf(ids.getValue("Zephyra")), opened)
    }

    @Test
    fun editingAGoalAndSavingUpdatesTheGame() {
        showScreen()
        composeRule.onNodeWithContentDescription("Edit the game on $shownDate").performClick()
        composeRule.onNodeWithText("Edit game").assertExists()

        composeRule.onNodeWithContentDescription("Add a goal for Ottoline").performScrollTo().performClick()
        composeRule.onNodeWithText("Save and recalculate").performClick()

        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText("2 – 0")).fetchSemanticsNodes().isNotEmpty()
        }
        val game = storedGame().single()
        assertEquals(Score(2, 0), game.score)
        assertEquals(2, game.teamA.first { it.playerId == ids.getValue("Ottoline") }.goals)
        composeRule.onNodeWithText("Game saved. Ratings recalculated.").assertExists()
    }

    @Test
    fun backWithChangesAsksBeforeDiscarding() {
        showScreen()
        composeRule.onNodeWithContentDescription("Edit the game on $shownDate").performClick()
        composeRule.onNodeWithContentDescription("Add a goal for Ottoline").performScrollTo().performClick()
        composeRule.onNodeWithText("← Back").performClick()
        composeRule.onNodeWithText("Discard your edits?").assertExists()
        composeRule.onNodeWithText("Discard").performClick()
        composeRule.onNodeWithText(shownDate).assertExists()
        assertEquals(1, storedGame().single().score?.a)
    }

    @Test
    fun deletingAGameAsksFirstAndEmptiesTheList() {
        showScreen()
        composeRule.onNodeWithContentDescription("Edit the game on $shownDate").performClick()
        composeRule.onNodeWithText("Delete game").performScrollTo().performClick()
        composeRule.onNodeWithText("Delete this game?").assertExists()
        composeRule.onNodeWithText("Everyone's ratings will be recalculated without it.", substring = true).assertExists()
        composeRule.onNodeWithText("Delete").performClick()

        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasText("No finalised games yet.")).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(storedGame().isEmpty())
    }
}
