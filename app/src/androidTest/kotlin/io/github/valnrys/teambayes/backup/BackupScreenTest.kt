package io.github.valnrys.teambayes.backup

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.valnrys.teambayes.AppShell
import io.github.valnrys.teambayes.Tab
import io.github.valnrys.teambayes.data.backup.BackupProblem
import io.github.valnrys.teambayes.data.backup.BackupSummary
import io.github.valnrys.teambayes.inMemoryContainer
import io.github.valnrys.teambayes.players.PLAYERS_LIST_TAG
import io.github.valnrys.teambayes.tabTag
import io.github.valnrys.teambayes.ui.theme.TeamBayesTheme
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Back up & restore page, drawn from plain states with a fake behind its buttons:
 * the summary it asks about, a refusal, the undo offer, first run's wording, and the way
 * in from the Players list.
 */
@RunWith(AndroidJUnit4::class)
class BackupScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val zone = ZoneId.of("Europe/London")

    /** Records what was tapped. */
    private class Taps : NoBackupActions() {
        val taps = mutableListOf<String>()
        override fun confirmRestore() { taps += "confirmRestore" }
        override fun cancelRestore() { taps += "cancelRestore" }
        override fun dismissRefusal() { taps += "dismissRefusal" }
        override fun askUndo() { taps += "askUndo" }
        override fun confirmUndo() { taps += "confirmUndo" }
        override fun keepRestored() { taps += "keepRestored" }
    }

    private val taps = Taps()
    private var state by mutableStateOf(BackupUiState())
    private var opened = mutableListOf<String>()

    private fun show(firstRun: Boolean = false) = composeRule.setContent {
        TeamBayesTheme {
            BackupScreen(
                state = state,
                actions = taps,
                firstRun = firstRun,
                onBack = { opened += "back" },
                onBackUp = { opened += "backUp" },
                onRestore = { opened += "restore" },
                zone = zone,
            )
        }
    }

    private val summary = BackupSummary(
        players = 17,
        games = 26,
        firstPlayed = Instant.parse("2026-05-14T11:00:00Z"),
        lastPlayed = Instant.parse("2026-12-09T12:00:00Z"),
        exportedAt = Instant.parse("2027-01-01T18:30:05Z"),
        gamesWithoutScore = 5,
    )

    private fun substring(text: String) = composeRule.onNode(hasText(text, substring = true))

    @Test
    fun theConfirmationShowsTheSummary_andSaysEverythingIsReplaced() {
        state = BackupUiState(restoreQuestion = RestoreQuestion(summary, phonePlayers = 12, phoneGames = 40))
        show()
        composeRule.onNodeWithText("Replace everything on this phone?").assertIsDisplayed()
        substring("This backup has 17 players and 26 games, played from").assertIsDisplayed()
        substring("It was saved on").assertIsDisplayed()
        composeRule.onNodeWithText("5 games have no recorded score.").assertIsDisplayed()
        composeRule.onNodeWithText(
            "Restoring replaces the 12 players and 40 games on this phone. A copy of what's here now is kept, so you can undo this.",
        ).assertIsDisplayed()

        composeRule.onNodeWithText("Replace").performClick()
        composeRule.onNodeWithText("Cancel").performClick()
        assertEquals(listOf("confirmRestore", "cancelRestore"), taps.taps)
    }

    @Test
    fun whenNoCopyCanBeKept_theQuestionAsksReplaceAnyway() {
        state = BackupUiState(restoreQuestion = RestoreQuestion(summary, phonePlayers = 12, phoneGames = 40, noCopy = BackupProblem.NoPlayers))
        show()
        composeRule.onNodeWithText("Can't keep a copy of what's on this phone, so this restore can't be undone. Replace anyway?").assertExists()
        composeRule.onNodeWithText("Replace anyway").performClick()
        assertEquals(listOf("confirmRestore"), taps.taps)
    }

    @Test
    fun aRefusedFile_saysWhy_andThatNothingChanged() {
        state = BackupUiState(refusal = BackupProblem.DuplicateName("Ottoline"))
        show()
        composeRule.onNodeWithText("Can't restore this file").assertIsDisplayed()
        composeRule.onNodeWithText("Two players are both called 'Ottoline'.").assertIsDisplayed()
        composeRule.onNodeWithText("Nothing on this phone was changed.").assertIsDisplayed()
        composeRule.onNodeWithText("OK").performClick()
        assertEquals(listOf("dismissRefusal"), taps.taps)
    }

    @Test
    fun afterARestore_theUndoOfferShows_andAsksBeforeUndoing() {
        state = BackupUiState(outcome = BackupOutcome.Restored(17, 26), copyKept = true, undoSince = Instant.parse("2027-01-01T18:30:00Z"))
        show()
        composeRule.onNodeWithText("Restored 17 players and 26 games.").assertIsDisplayed()
        substring("A backup was restored on").assertIsDisplayed()
        composeRule.onNodeWithText("Undo restore").performClick()
        composeRule.onNodeWithText("Keep restored data").performClick()
        assertEquals(listOf("askUndo", "keepRestored"), taps.taps)

        state = state.copy(undoQuestion = UndoQuestion(players = 12, games = 40, savedAt = null))
        composeRule.onNodeWithText("Undo the restore?").assertIsDisplayed()
        substring("This puts back the 12 players and 40 games").assertIsDisplayed()
        composeRule.onNode(hasText("Undo restore") and hasAnyAncestor(isDialog())).performClick()
        assertEquals("confirmUndo", taps.taps.last())
    }

    @Test
    fun aSavedBackup_withAnUnfinishedGame_saysThatGameIsNotInTheFile() {
        state = BackupUiState(outcome = BackupOutcome.Saved(12, 34, unfinishedLeftOut = true))
        show()
        composeRule.onNodeWithText("Saved 12 players and 34 games. The unfinished match day isn't in the file: finish it and back up again to include that game.").assertIsDisplayed()
    }

    @Test
    fun theBackUpSection_saysTheFileHoldsNames() {
        state = BackupUiState(outcome = BackupOutcome.Saved(12, 34))
        show()
        composeRule.onNodeWithText("Saved 12 players and 34 games.").assertIsDisplayed()
        composeRule.onNodeWithText("The file holds your players' names. Keep it somewhere private.").assertExists()
        composeRule.onNodeWithText("Back up to a file").performClick()
        composeRule.onNodeWithText("Restore from a file").performClick()
        assertEquals(listOf("backUp", "restore"), opened)
    }

    @Test
    fun onFirstRun_onlyRestoreShows_andTheConfirmationSaysNothingIsReplaced() {
        state = BackupUiState(restoreQuestion = RestoreQuestion(summary.copy(gamesWithoutScore = 0), phonePlayers = 0, phoneGames = 0))
        show(firstRun = true)
        composeRule.onNodeWithText("Restore this backup?").assertIsDisplayed()
        composeRule.onNodeWithText("There's nothing on this phone yet, so nothing will be replaced.").assertIsDisplayed()
        composeRule.onNodeWithText("Restore").performClick()
        assertEquals(listOf("confirmRestore"), taps.taps)

        state = BackupUiState(outcome = BackupOutcome.Restored(17, 26))
        composeRule.onNodeWithText("Back up to a file").assertDoesNotExist()
        composeRule.onNodeWithText("Restored 17 players and 26 games.").assertIsDisplayed()
        composeRule.onNodeWithText("Continue →").performClick()
        assertEquals(listOf("back"), opened)
    }

    @Test
    fun aPendingGame_blocksRestore_andSaysWhatToDo() {
        state = BackupUiState(pendingGame = true)
        show()
        composeRule.onNodeWithText("There's an unfinished game on Match day. Finish or discard it there before restoring.").assertExists()
        composeRule.onNodeWithText("Restore from a file").assertIsNotEnabled()
    }

    @Test
    fun whileAnUndoIsOnOffer_restoreIsOff_andSaysWhy_butBackUpIsOn() {
        state = BackupUiState(copyKept = true, undoSince = Instant.parse("2027-01-01T18:30:00Z"))
        show()
        composeRule.onNodeWithText("Undo the last restore or choose Keep restored data before restoring again.").assertExists()
        composeRule.onNodeWithText("Restore from a file").assertIsNotEnabled()
        composeRule.onNodeWithText("Back up to a file").assertIsEnabled()
    }

    @Test
    fun aCopyThatCantBePutBack_isOfferedOnlyForRemoving_inWordsForItsKind() {
        val words = mapOf(
            SafetyCopy.Kind.NOT_RESTORED to "A restore didn't go ahead, and the copy of this phone's data made before it couldn't be removed. Remove it before restoring again.",
            SafetyCopy.Kind.PUT_BACK to "The last restore was undone, but the copy it put back couldn't be removed. Remove it before restoring again.",
            SafetyCopy.Kind.UNSURE to "A copy of this phone's data from an earlier restore is kept. This app can't tell whether putting it back would be right, so it only offers to remove it.",
        )
        state = BackupUiState(copyKept = true, undoSince = Instant.parse("2027-01-01T18:30:00Z"), copyKind = SafetyCopy.Kind.UNSURE)
        show()
        words.forEach { (kind, text) ->
            state = state.copy(copyKind = kind)
            composeRule.onNodeWithText(text).assertIsDisplayed()
            composeRule.onNodeWithText("Undo restore").assertDoesNotExist()
            composeRule.onNodeWithText("Keep restored data").assertDoesNotExist()
            composeRule.onNodeWithText("Remove the kept copy before restoring again.").assertExists()
            composeRule.onNodeWithText("Restore from a file").assertIsNotEnabled()
        }
        composeRule.onNodeWithText("Remove the copy").performClick()
        assertEquals(listOf("keepRestored"), taps.taps)
    }

    @Test
    fun onFirstRun_aLeftoverCopy_isOffered_soItCanBeDecided() {
        state = BackupUiState(copyKept = true, undoSince = Instant.parse("2027-01-01T18:30:00Z"))
        show(firstRun = true)
        composeRule.onNodeWithText("Keep restored data").performClick()
        composeRule.onNodeWithText("Restore from a file").assertIsNotEnabled()
        assertEquals(listOf("keepRestored"), taps.taps)
    }

    @Test
    fun whileBusy_theButtonsAreOff_andTheWorkIsSaid() {
        state = BackupUiState(work = BackupWork.RESTORING, copyKept = true, undoSince = Instant.parse("2027-01-01T18:30:00Z"))
        show()
        composeRule.onNodeWithText("Restoring…").assertIsDisplayed()
        composeRule.onNodeWithText("Back up to a file").assertIsNotEnabled()
        composeRule.onNodeWithText("Restore from a file").assertIsNotEnabled()
        composeRule.onNodeWithText("Undo restore").assertIsNotEnabled()
    }

    @Test
    fun aFailure_isSaidInWords() {
        state = BackupUiState(outcome = BackupOutcome.ReadFailed)
        show()
        composeRule.onNodeWithTag(BACKUP_OUTCOME_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("Couldn't open that file. Nothing on this phone was changed.").assertIsDisplayed()
    }

    @Test
    fun thePlayersListOpensThePage_andBackReturnsToIt() {
        val container = inMemoryContainer()
        try {
            runBlocking { container.playerRepository.addPlayersInOrder(listOf("Ottoline", "Bramwell")) }
            composeRule.setContent { TeamBayesTheme { AppShell(container) } }
            composeRule.onNodeWithTag(tabTag(Tab.PLAYERS)).performClick()
            composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText("Bramwell").fetchSemanticsNodes().isNotEmpty() }
            composeRule.onNodeWithTag(PLAYERS_LIST_TAG).performScrollToNode(hasText("Back up & restore"))
            composeRule.onNodeWithText("Back up & restore").performClick()
            composeRule.onNodeWithTag(BACKUP_PAGE_TAG).assertIsDisplayed()

            composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
            composeRule.onNodeWithTag(PLAYERS_LIST_TAG).assertIsDisplayed()
            composeRule.onNodeWithTag(tabTag(Tab.PLAYERS)).assertExists()
        } finally {
            container.database.close()
        }
    }
}
