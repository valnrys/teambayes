package io.github.valnrys.teambayes.rankings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.inMemoryContainer
import io.github.valnrys.teambayes.ui.theme.TeamBayesTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Rankings on a device or emulator, on a fresh in-memory database with invented players. */
@RunWith(AndroidJUnit4::class)
class RankingsScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val container = inMemoryContainer()
    private val opened = mutableListOf<String>()

    @After
    fun closeDatabase() = container.database.close()

    private fun show() {
        composeRule.setContent {
            TeamBayesTheme { RankingsRoute(container, onOpenPlayer = { opened += it }) }
        }
    }

    /**
     * Ottoline (Bibs) beats Bramwell (Non-bibs) three times, scoring once each time, so both
     * are ranked; Zephyra then plays one game and is provisional. Returns name -> id.
     */
    private fun seed(): Map<String, String> = runBlocking {
        container.playerRepository.addPlayersInOrder(listOf("Ottoline", "Bramwell", "Zephyra"))
        val ids = container.playerRepository.players.first().associate { it.name to it.id }
        val games = container.gameRepository
        repeat(3) { day ->
            games.savePending(day * 86_400_000L, listOf(ids.getValue("Ottoline")), listOf(ids.getValue("Bramwell")), Selection.MANUAL)
            games.setGoals(ids.getValue("Ottoline"), 1)
            games.finalise(Outcome.A_WINS, 1, 0)
        }
        games.savePending(9 * 86_400_000L, listOf(ids.getValue("Zephyra")), listOf(ids.getValue("Bramwell")), Selection.MANUAL)
        games.finalise(Outcome.DRAW, 0, 0)
        ids
    }

    @Test
    fun emptyStateExplainsHowToGetRanked() {
        show()
        composeRule.onNodeWithText("No ranked players yet", substring = true).assertIsDisplayed()
    }

    @Test
    fun tableShowsRankedPlayersAndTheProvisionalShelf() {
        val ids = seed()
        show()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag(RANKINGS_ROW_TAG_PREFIX + ids.getValue("Ottoline")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(RANKINGS_ROW_TAG_PREFIX + ids.getValue("Ottoline")).assertIsDisplayed()
        // Ottoline: rank 1 (skill is the highest), 3-0-0, 3 goals, 3 games, form win x3.
        composeRule.onNode(
            hasContentDescription("Rank 1. Ottoline.", substring = true) and
                hasContentDescription("Won 3, drawn 0, lost 0. Goals 3. Games played 3.", substring = true) and
                hasContentDescription("Form, oldest first: win, win, win", substring = true),
        ).assertIsDisplayed()
        composeRule.onNodeWithText("Provisional", ignoreCase = true).assertIsDisplayed()
        composeRule.onNodeWithTag(RANKINGS_PROVISIONAL_TAG_PREFIX + ids.getValue("Zephyra")).assertIsDisplayed()
        composeRule.onNode(hasContentDescription("Zephyra. Provisional, 1 of 3 games played", substring = true)).assertIsDisplayed()
    }

    @Test
    fun tappingARowOpensThatPlayer() {
        val ids = seed()
        show()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag(RANKINGS_ROW_TAG_PREFIX + ids.getValue("Ottoline")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(RANKINGS_ROW_TAG_PREFIX + ids.getValue("Ottoline")).performClick()
        composeRule.onNodeWithTag(RANKINGS_PROVISIONAL_TAG_PREFIX + ids.getValue("Zephyra")).performClick()
        assertEquals(listOf(ids.getValue("Ottoline"), ids.getValue("Zephyra")), opened)
    }
}
