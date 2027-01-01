package io.github.valnrys.teambayes.players

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.test.espresso.Espresso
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

/**
 * The Players tab on a device or emulator, driven the way a person would: by visible text
 * and by the names TalkBack reads out.
 *
 * Each test gets the app's real repositories on a fresh in-memory database with four
 * invented players. Augustina beat Bramwell in one finished game (so neither can be
 * deleted), Kazimir is inactive, and Ottoline has played nothing.
 */
@RunWith(AndroidJUnit4::class)
class PlayersScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var augustinaId: String

    private val container = inMemoryContainer().apply {
        runBlocking {
            augustinaId = playerRepository.addPlayer("Augustina", 30.0)
            val bramwell = playerRepository.addPlayer("Bramwell", 20.0)
            val kazimir = playerRepository.addPlayer("Kazimir", 25.0)
            playerRepository.addPlayer("Ottoline", 25.0)
            playerRepository.setActive(kazimir, false)
            gameRepository.savePending(1_700_000_000_000L, listOf(augustinaId), listOf(bramwell), Selection.MANUAL)
            gameRepository.finalise(Outcome.A_WINS, 0, 0)
        }
    }

    @After
    fun closeDatabase() = container.database.close()

    private var requestsHandled = 0
    private var leaves = 0

    private fun showScreen(request: String? = null, waitFor: String = "Show inactive") {
        composeRule.setContent {
            TeamBayesTheme {
                PlayersRoute(
                    container = container,
                    openPlayerRequest = request,
                    onOpenPlayerRequestHandled = { requestsHandled++ },
                    onLeavePlayerDetail = { leaves++ },
                )
            }
        }
        waitForText(waitFor)
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun exists(description: String) =
        composeRule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()

    private fun storedNames() = runBlocking { container.playerRepository.players.first().map { it.name } }

    @Test
    fun list_showsActivePlayersAndRevealsInactiveOnRequest() {
        showScreen()
        listOf("Augustina", "Bramwell", "Ottoline").forEach { composeRule.onNodeWithText(it).assertIsDisplayed() }
        assertEquals(0, composeRule.onAllNodesWithText("Kazimir").fetchSemanticsNodes().size)

        composeRule.onNodeWithText("Show inactive").performClick()
        composeRule.onNodeWithText("Kazimir").assertIsDisplayed()
        composeRule.onNodeWithText("Inactive", ignoreCase = true).assertIsDisplayed()
    }

    @Test
    fun list_offersDeleteOnlyToSomeoneWhoHasNeverPlayed() {
        showScreen()
        assertEquals(true, exists("Delete Ottoline"))
        assertEquals(false, exists("Delete Augustina"))
        assertEquals(false, exists("Delete Bramwell"))
    }

    @Test
    fun list_searchNarrowsTheRows() {
        showScreen()
        composeRule.onNodeWithText("Search players…").performTextReplacement("ram")
        composeRule.onNodeWithText("Bramwell").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("Ottoline").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Search players…").performTextReplacement("zzz")
        composeRule.onNodeWithText("No players found.").assertIsDisplayed()
    }

    private val newPlayerField get() = composeRule.onNode(hasSetTextAction() and hasText("+ New player"))
    private val ottolineRenameField get() = composeRule.onNode(hasSetTextAction() and hasText("Ottoline"))

    @Test
    fun newPlayer_focusesWhenTappedButNotWhenTheTabIsShownAgain() {
        // Stands in for switching tabs: the screen leaves and comes back, its ViewModel kept.
        var shown by mutableStateOf(true)
        composeRule.setContent {
            TeamBayesTheme {
                if (shown) PlayersRoute(container = container, openPlayerRequest = null, onOpenPlayerRequestHandled = {}, onLeavePlayerDetail = {})
            }
        }
        waitForText("Show inactive")
        composeRule.onNodeWithText("+ New player").performClick()
        newPlayerField.assertIsFocused()

        shown = false
        composeRule.waitForIdle()
        shown = true
        waitForText("Show inactive")
        newPlayerField.assertIsDisplayed().assertIsNotFocused()
    }

    @Test
    fun rename_takesFocusFromTheNewPlayerField() {
        showScreen()
        composeRule.onNodeWithText("+ New player").performClick()
        newPlayerField.assertIsFocused()

        composeRule.onNodeWithContentDescription("Rename Ottoline").performClick()
        ottolineRenameField.assertIsFocused()
        newPlayerField.assertIsNotFocused()
    }

    @Test
    fun rename_opensWithTheCursorAtTheEndSoTypingAddsToTheName() {
        showScreen()
        composeRule.onNodeWithContentDescription("Rename Ottoline").performClick()
        ottolineRenameField
            .assertIsFocused()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange("Ottoline".length)))
        // Typed where the cursor is, as the keyboard does.
        ottolineRenameField.performTextInput("-Rose")
        composeRule.onNode(hasSetTextAction() and hasText("Ottoline-Rose")).assertIsFocused()
        composeRule.onNodeWithContentDescription("Save the new name for Ottoline").performClick()
        waitForText("Ottoline-Rose")
        assertEquals(true, "Ottoline-Rose" in storedNames())
    }

    @Test
    fun rename_changesTheNameOnScreenAndInStorage() {
        showScreen()
        composeRule.onNodeWithContentDescription("Rename Ottoline").performClick()
        composeRule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Ottoline")).performTextReplacement("Ottolina")
        composeRule.onNodeWithContentDescription("Save the new name for Ottoline").performClick()
        waitForText("Ottolina")
        assertEquals(true, "Ottolina" in storedNames())
        assertEquals(false, "Ottoline" in storedNames())
    }

    @Test
    fun rename_toAnotherPlayersNameShowsTheMessageAndChangesNothing() {
        showScreen()
        composeRule.onNodeWithContentDescription("Rename Ottoline").performClick()
        composeRule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Ottoline")).performTextReplacement("bramwell")
        composeRule.onNodeWithContentDescription("Save the new name for Ottoline").performClick()
        composeRule.onNodeWithText("Player 'bramwell' already exists").assertIsDisplayed()
        assertEquals(true, "Ottoline" in storedNames())
    }

    @Test
    fun rename_crossAbandonsTheChange() {
        showScreen()
        composeRule.onNodeWithContentDescription("Rename Ottoline").performClick()
        composeRule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Ottoline")).performTextReplacement("Ottolina")
        composeRule.onNodeWithContentDescription("Cancel renaming Ottoline").performClick()
        composeRule.onNodeWithText("Ottoline").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodes(hasSetTextAction() and androidx.compose.ui.test.hasText("Ottolina")).fetchSemanticsNodes().size)
        assertEquals(true, "Ottoline" in storedNames())
        assertEquals(false, "Ottolina" in storedNames())
    }

    @Test
    fun rename_backAbandonsTheChange() {
        showScreen()
        composeRule.onNodeWithContentDescription("Rename Ottoline").performClick()
        composeRule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText("Ottoline")).performTextReplacement("Ottolina")
        // Once to close the keyboard, if it's up; then the back that closes the field.
        Espresso.closeSoftKeyboard()
        Espresso.pressBack()
        composeRule.waitUntil(5_000) { !exists("Cancel renaming Ottoline") }
        assertEquals(true, "Ottoline" in storedNames())
        assertEquals(false, "Ottolina" in storedNames())
    }

    @Test
    fun deactivate_movesThePlayerOffTheDefaultListAndUndoBringsThemBack() {
        showScreen()
        composeRule.onNodeWithContentDescription("Deactivate Ottoline").performClick()
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("Ottoline").fetchSemanticsNodes().isEmpty() }
        waitForText("Ottoline deactivated")
        composeRule.onNodeWithText("Undo").performClick()
        waitForText("Ottoline")
    }

    @Test
    fun delete_asksFirstThenRemoves() {
        showScreen()
        composeRule.onNodeWithContentDescription("Delete Ottoline").performClick()
        composeRule.onNodeWithText("Delete Ottoline?").assertIsDisplayed()
        composeRule.onNodeWithText("Delete").performClick()
        composeRule.waitUntil(5_000) { "Ottoline" !in storedNames() }
    }

    @Test
    fun tappingAName_opensTheDetailPageAndBackReturnsToTheList() {
        showScreen()
        composeRule.onNodeWithText("Augustina").performClick()
        waitForText("← Players")
        composeRule.onNodeWithText("Rating history", ignoreCase = true).assertIsDisplayed()
        // Each stat box is one spoken phrase, so TalkBack (and this test) read it whole.
        composeRule.onNodeWithContentDescription("W-D-L: 1-0-0").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Games: 1").assertIsDisplayed()
        // One game plus the starting point is two points: enough for a line.
        composeRule.onNodeWithTag(RATING_CHART_TAG).assertIsDisplayed()

        composeRule.onNodeWithText("← Players").performClick()
        waitForText("Show inactive")
        assertEquals(1, leaves)
    }

    @Test
    fun detail_ofSomeoneWithNoGamesSaysThereIsNotEnoughYet() {
        showScreen()
        composeRule.onNodeWithText("Ottoline").performClick()
        waitForText("Not enough games yet for a full rating record.")
        composeRule.onNodeWithText("Not enough games yet for a trend line.").assertIsDisplayed()
    }

    @Test
    fun aRequestFromAnotherTab_opensThatPlayersPageAndIsMarkedHandled() {
        showScreen(request = augustinaId, waitFor = "← Players")
        composeRule.onNodeWithText("Augustina").assertIsDisplayed()
        assertEquals(1, requestsHandled)
    }

    @Test
    fun aRequestForAPlayerWhoNoLongerExists_isHandledAndLeavesTheTab() {
        showScreen(request = "nobody")
        composeRule.waitUntil(5_000) { leaves == 1 }
        assertEquals(1, requestsHandled)
        composeRule.onNodeWithText("Show inactive").assertIsDisplayed()
    }
}
