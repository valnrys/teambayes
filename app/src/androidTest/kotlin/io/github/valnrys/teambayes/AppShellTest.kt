package io.github.valnrys.teambayes

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.valnrys.teambayes.ui.theme.TeamBayesTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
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
