package io.github.valnrys.teambayes

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.valnrys.teambayes.backup.BACKUP_ENTRY_TAG
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.players.PLAYERS_LIST_TAG
import io.github.valnrys.teambayes.ui.theme.TeamBayesTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The tabs on a phone: switching keeps each tab's state, back from another tab lands on
 * Match day, and the state survives being saved and restored (as on rotation).
 */
@RunWith(AndroidJUnit4::class)
class AppShellTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val container = inMemoryContainer()

    @Before
    fun seedPlayers() = runBlocking {
        container.playerRepository.addPlayersInOrder(listOf("Ottoline", "Bramwell", "Zephyra", "Kazimir"))
    }

    @After
    fun closeDatabase() = container.database.close()

    private fun waitForText(text: String) {
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tab(tab: Tab) = composeRule.onNodeWithTag(tabTag(tab))

    private fun pressBack() = composeRule.runOnUiThread {
        composeRule.activity.onBackPressedDispatcher.onBackPressed()
    }

    @Test
    fun thePlayersListKeepsItsPlaceWhileBackUpAndRestoreIsOpen() {
        // Enough players that the Back up & restore row starts well below the screen.
        runBlocking { (1..30).forEach { container.playerRepository.addPlayer("Squad member %02d".format(it), 25.0) } }
        composeRule.setContent { TeamBayesTheme { AppShell(container) } }
        waitForText("Who's playing?")
        tab(Tab.PLAYERS).performClick()
        waitForText("Show inactive")

        composeRule.onNodeWithTag(PLAYERS_LIST_TAG).performScrollToNode(hasTestTag(BACKUP_ENTRY_TAG))
        composeRule.onNodeWithTag(BACKUP_ENTRY_TAG).performClick()
        waitForText("Back up to a file")
        composeRule.onNodeWithText("← Players").performClick()

        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithTag(PLAYERS_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag(BACKUP_ENTRY_TAG).assertIsDisplayed()
        // The top of the list (the "Show inactive" switch) is scrolled away, as it was.
        assertEquals(0, composeRule.onAllNodesWithText("Show inactive").fetchSemanticsNodes().size)
    }

    @Test
    fun thePlayersListKeepsItsPlaceWhileAPlayersPageIsOpen() {
        runBlocking { (1..30).forEach { container.playerRepository.addPlayer("Squad member %02d".format(it), 25.0) } }
        composeRule.setContent { TeamBayesTheme { AppShell(container) } }
        waitForText("Who's playing?")
        tab(Tab.PLAYERS).performClick()
        waitForText("Show inactive")

        composeRule.onNodeWithTag(PLAYERS_LIST_TAG).performScrollToNode(hasText("Squad member 30"))
        composeRule.onNodeWithText("Squad member 30").performClick()
        waitForText("← Players")
        composeRule.onNodeWithText("← Players").performClick()

        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithTag(PLAYERS_LIST_TAG).fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithText("Squad member 30").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("Show inactive").fetchSemanticsNodes().size)
    }

    @Test
    fun switchingTabsKeepsMatchDaysTicks() {
        composeRule.setContent { TeamBayesTheme { AppShell(container) } }
        waitForText("Who's playing?")
        tab(Tab.MATCH_DAY).assertIsSelected()
        composeRule.onNode(hasText("Ottoline") and isToggleable()).performClick()

        tab(Tab.PLAYERS).performClick()
        tab(Tab.PLAYERS).assertIsSelected()
        tab(Tab.HISTORY).performClick()
        tab(Tab.MATCH_DAY).performClick()

        waitForText("Who's playing?")
        composeRule.onNode(hasText("Ottoline") and isToggleable()).assertIsOn()
        composeRule.onNodeWithText("1 selected").assertExists()
    }

    @Test
    fun backFromAnotherTabGoesToMatchDay() {
        composeRule.setContent { TeamBayesTheme { AppShell(container) } }
        waitForText("Who's playing?")
        tab(Tab.RANKINGS).performClick()
        tab(Tab.RANKINGS).assertIsSelected()

        pressBack()

        tab(Tab.MATCH_DAY).assertIsSelected()
        waitForText("Who's playing?")
    }

    /** Ottoline beats Bramwell once, so both show on Rankings (as provisional). */
    private fun seedAGame() = runBlocking {
        val ids = container.playerRepository.players.first().associate { it.name to it.id }
        container.gameRepository.savePending(1_700_000_000_000L, listOf(ids.getValue("Ottoline")), listOf(ids.getValue("Bramwell")), Selection.MANUAL)
        container.gameRepository.finalise(Outcome.A_WINS, 0, 0)
    }

    private fun openOttolineFromRankings() {
        seedAGame()
        composeRule.setContent { TeamBayesTheme { AppShell(container) } }
        waitForText("Who's playing?")
        tab(Tab.RANKINGS).performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasContentDescription("Ottoline.", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasContentDescription("Ottoline.", substring = true)).performClick()
        // The page's back button names where it goes.
        waitForText("← Rankings")
        tab(Tab.PLAYERS).assertIsSelected()
    }

    @Test
    fun aPlayerOpenedFromRankings_backGestureReturnsToRankings() {
        openOttolineFromRankings()
        pressBack()
        tab(Tab.RANKINGS).assertIsSelected()
    }

    @Test
    fun aPlayerOpenedFromRankings_backButtonReturnsToRankings() {
        openOttolineFromRankings()
        composeRule.onNodeWithText("← Rankings").performClick()
        tab(Tab.RANKINGS).assertIsSelected()
    }

    @Test
    fun tappingPlayersAgainOnAPlayersPage_showsTheList() {
        openOttolineFromRankings()
        tab(Tab.PLAYERS).performClick()
        waitForText("Show inactive")
        tab(Tab.PLAYERS).assertIsSelected()
        assertEquals(0, composeRule.onAllNodesWithText("← Rankings").fetchSemanticsNodes().size)
    }

    @Test
    fun theChosenTabSurvivesASaveAndRestore() {
        val restorer = StateRestorationTester(composeRule)
        restorer.setContent { TeamBayesTheme { AppShell(container) } }
        waitForText("Who's playing?")
        tab(Tab.HISTORY).performClick()

        restorer.emulateSavedInstanceStateRestore()

        tab(Tab.HISTORY).assertIsSelected()
    }
}
