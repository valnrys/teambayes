package io.github.valnrys.teambayes.players

import androidx.lifecycle.SavedStateHandle
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.data.PendingGame
import io.github.valnrys.teambayes.data.PlayerGoals
import io.github.valnrys.teambayes.data.RatingsRepository
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.data.finalGame
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.fakes.InMemoryGameRepository
import io.github.valnrys.teambayes.fakes.InMemoryPlayerRepository
import io.github.valnrys.teambayes.matchday.MAX_NAME_LENGTH
import io.github.valnrys.teambayes.matchday.startingMuAt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Tests for [PlayersViewModel] that run on the laptop. Storage is in memory; the
 * "main thread" is unconfined, so every launch runs at once and a test reads the result
 * straight after the call.
 *
 * Four invented players: Augustina and Bramwell have played a game together (so can't be
 * deleted), Kazimir is inactive, and Ottoline is new and has played nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayersViewModelTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(mainDispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun stored(id: String, name: String, active: Boolean = true, mu: Double = 25.0) =
        StoredPlayer(id, name, active, mu, createdAt = 0)

    private val augustina = stored("a", "Augustina", mu = 30.0)
    private val bramwell = stored("b", "Bramwell", mu = 20.0)
    private val kazimir = stored("k", "Kazimir", active = false)
    private val ottoline = stored("o", "Ottoline", mu = 25.0)

    private val games = InMemoryGameRepository(listOf(finalGame("g1", listOf("a"), listOf("b"), Outcome.A_WINS, playedAt = 1_000)))
    private val players = InMemoryPlayerRepository(listOf(augustina, bramwell, kazimir, ottoline), games = games)
    private val savedState = SavedStateHandle()

    private fun newViewModel(handle: SavedStateHandle = savedState) = PlayersViewModel(
        playerRepository = players,
        ratingsRepository = RatingsRepository(players, games, dispatcher = mainDispatcher),
        savedStateHandle = handle,
    )

    private val PlayersViewModel.now get() = state.value
    private val PlayersViewModel.names get() = now.visiblePlayers.map { it.name }

    // ---- Filter and search -------------------------------------------------------------

    @Test
    fun list_hidesInactiveByDefaultAndShowsThemOnRequest() {
        val vm = newViewModel()
        assertFalse(vm.now.loading)
        assertEquals(listOf("Augustina", "Bramwell", "Ottoline"), vm.names)
        vm.setShowInactive(true)
        assertEquals(listOf("Augustina", "Bramwell", "Kazimir", "Ottoline"), vm.names)
    }

    @Test
    fun search_ignoresCaseAndMatchesAnywhereInTheName() {
        val vm = newViewModel()
        vm.setSearch("RAM")
        assertEquals(listOf("Bramwell"), vm.names)
        vm.setSearch("  o  ")
        assertEquals(listOf("Ottoline"), vm.names)
        vm.setSearch("zzz")
        assertTrue(vm.names.isEmpty())
    }

    @Test
    fun search_respectsTheInactiveToggle() {
        val vm = newViewModel()
        vm.setSearch("kaz")
        assertTrue(vm.names.isEmpty())
        vm.setShowInactive(true)
        assertEquals(listOf("Kazimir"), vm.names)
    }

    // ---- Rename ------------------------------------------------------------------------

    @Test
    fun rename_savesANewName() {
        val vm = newViewModel()
        vm.startRename("o")
        assertEquals("Ottoline", vm.now.renaming?.text)
        vm.setRenameText("  Ottolina   Rose ")
        vm.commitRename("o")
        assertNull(vm.now.renaming)
        assertTrue("Ottolina Rose" in vm.names)
    }

    @Test
    fun rename_toAnotherPlayersNameKeepsTheFieldOpenWithAMessage() {
        val vm = newViewModel()
        vm.startRename("o")
        vm.setRenameText("bramwell")
        vm.commitRename("o")
        assertEquals("bramwell", vm.now.renaming?.duplicate)
        assertTrue("Ottoline" in vm.names)
        // Changing the text clears the message.
        vm.setRenameText("Bramwe")
        assertNull(vm.now.renaming?.duplicate)
    }

    @Test
    fun rename_toAnInactivePlayersNameIsAlsoADuplicate() {
        val vm = newViewModel()
        vm.startRename("o")
        vm.setRenameText("KAZIMIR")
        vm.commitRename("o")
        assertEquals("KAZIMIR", vm.now.renaming?.duplicate)
    }

    @Test
    fun rename_toStorageRefusedDuplicateAlsoShowsTheMessage() {
        // The screen's own check sees only the players it has loaded; a name added a
        // moment ago on another path is caught by storage, and the result is the same.
        val slow = InMemoryPlayerRepository(listOf(augustina, ottoline), reportAddsAtOnce = false)
        val noGames = InMemoryGameRepository()
        val vm = PlayersViewModel(slow, RatingsRepository(slow, noGames, dispatcher = mainDispatcher), SavedStateHandle())
        runBlocking { slow.addPlayer("Zephyra", 25.0) } // stored, not yet reported
        vm.startRename("o")
        vm.setRenameText("Zephyra")
        vm.commitRename("o")
        assertEquals("Zephyra", vm.now.renaming?.duplicate)
    }

    @Test
    fun rename_blankOrUnchangedJustCloses() {
        val vm = newViewModel()
        vm.startRename("o")
        vm.setRenameText("   ")
        vm.commitRename("o")
        assertNull(vm.now.renaming)
        vm.startRename("o")
        vm.setRenameText(" Ottoline ")
        vm.commitRename("o")
        assertNull(vm.now.renaming)
        assertNull(vm.now.notice)
        assertEquals(listOf("Augustina", "Bramwell", "Ottoline"), vm.names)
    }

    @Test
    fun rename_ownNameInADifferentCaseIsAllowed() {
        val vm = newViewModel()
        vm.startRename("o")
        vm.setRenameText("OTTOLINE")
        vm.commitRename("o")
        assertNull(vm.now.renaming)
        assertTrue("OTTOLINE" in vm.names)
    }

    @Test
    fun rename_textIsCutToTheMaximumLength() {
        val vm = newViewModel()
        vm.startRename("o")
        vm.setRenameText("x".repeat(MAX_NAME_LENGTH + 20))
        assertEquals(MAX_NAME_LENGTH, vm.now.renaming?.text?.length)
    }

    @Test
    fun rename_aCommitFromAnotherRowIsIgnored() {
        val vm = newViewModel()
        vm.startRename("o")
        vm.setRenameText("Different")
        vm.commitRename("b") // a field that has already closed reporting its focus loss
        assertNotNull(vm.now.renaming)
        vm.cancelRename()
        vm.commitRename("o")
        assertTrue("Ottoline" in vm.names)
    }

    @Test
    fun rename_anotherPencilWhileSavingWaitsItsTurn() {
        val vm = newViewModel()
        players.writeGate = CompletableDeferred()
        vm.startRename("o")
        vm.setRenameText("Ottolina")
        vm.commitRename("o")
        assertTrue(vm.now.renaming!!.saving)
        vm.startRename("b") // ignored: the save in flight would otherwise close Bramwell's field
        assertEquals("o", vm.now.renaming!!.id)
        players.writeGate!!.complete(Unit)
        assertNull(vm.now.renaming)
        assertTrue("Ottolina" in vm.names)
    }

    @Test
    fun rename_failedWriteShowsANoticeAndKeepsWhatWasTyped() {
        val vm = newViewModel()
        players.failWrites = true
        vm.startRename("o")
        vm.setRenameText("Ottolina")
        vm.commitRename("o")
        assertEquals(R.string.players_notice_rename_failed, vm.now.notice?.message)
        assertEquals("Ottolina", vm.now.renaming?.text)
        assertFalse(vm.now.renaming!!.saving)
        assertTrue("Ottoline" in vm.names)
    }

    @Test
    fun rename_ofAPlayerDeletedMeanwhileSaysSo() {
        val vm = newViewModel()
        vm.startRename("o")
        vm.setRenameText("Ottolina")
        runBlocking { players.deletePlayer("o") }
        vm.commitRename("o")
        assertEquals(R.string.players_notice_gone, vm.now.notice?.message)
        assertNull(vm.now.renaming)
    }

    // ---- Deactivate, reactivate ---------------------------------------------------------

    @Test
    fun toggleActive_deactivatesAndReactivates() {
        val vm = newViewModel()
        vm.toggleActive("o")
        assertFalse(vm.names.contains("Ottoline"))
        vm.toggleActive("k")
        assertTrue(vm.now.players.first { it.id == "k" }.active)
        vm.toggleActive("o")
        assertTrue(vm.names.contains("Ottoline"))
    }

    @Test
    fun toggleActive_failedWriteShowsANotice() {
        val vm = newViewModel()
        players.failWrites = true
        vm.toggleActive("o")
        assertEquals(R.string.players_notice_active_failed, vm.now.notice?.message)
        assertTrue(vm.now.players.first { it.id == "o" }.active)
        vm.noticeShown(vm.now.notice!!.id)
        assertNull(vm.now.notice)
    }

    @Test
    fun deactivate_saysSoWithAnUndoThatReactivates() {
        val vm = newViewModel()
        vm.toggleActive("o")
        val notice = vm.now.notice!!
        assertEquals(R.string.players_notice_deactivated, notice.message)
        assertEquals("Ottoline", notice.argument)
        assertEquals(R.string.players_undo, notice.action)
        assertFalse("Ottoline" in vm.names)

        vm.noticeAction(notice)
        assertTrue("Ottoline" in vm.names)
        assertTrue(players.players.value.first { it.id == "o" }.active)
    }

    @Test
    fun reactivate_needsNoNotice() {
        val vm = newViewModel()
        vm.toggleActive("k")
        assertNull(vm.now.notice)
    }

    // ---- Reading storage --------------------------------------------------------------------

    @Test
    fun load_aFailedReadSaysSoUntilAReadWorks() = kotlinx.coroutines.test.runTest(mainDispatcher) {
        var reads = 0
        val inner = players
        val flaky = object : io.github.valnrys.teambayes.data.PlayerRepository by inner {
            override val players = kotlinx.coroutines.flow.flow {
                reads++
                if (reads <= 2) error("Read failed")
                emitAll(inner.players)
            }
        }
        val vm = PlayersViewModel(flaky, RatingsRepository(inner, games, dispatcher = mainDispatcher), SavedStateHandle())
        assertFalse(vm.now.loading)
        assertTrue("Not 'No players found': the list shows the problem instead", vm.now.failed)
        assertNull("No snackbar: the message stays on the list", vm.now.notice)

        testScheduler.advanceTimeBy(1_100) // the first retry fails too
        assertTrue(vm.now.failed)
        testScheduler.advanceTimeBy(2_100) // the second works
        assertFalse(vm.now.failed)
        assertEquals(listOf("Augustina", "Bramwell", "Ottoline"), vm.names)
    }

    // ---- Notices --------------------------------------------------------------------------

    @Test
    fun notice_theSameMessageTwiceIsTwoNotices() {
        val vm = newViewModel()
        players.failWrites = true
        vm.toggleActive("o")
        val first = vm.now.notice!!
        vm.toggleActive("o")
        val second = vm.now.notice!!
        assertEquals(first.message, second.message)
        assertNotEquals("A repeat must look new, or the snackbar won't show it", first, second)
    }

    @Test
    fun notice_anOldNoticeFinishingDoesNotClearANewerOne() {
        val vm = newViewModel()
        players.failWrites = true
        vm.toggleActive("o")
        val first = vm.now.notice!!
        vm.toggleActive("o")
        val second = vm.now.notice!!
        vm.noticeShown(first.id) // the first snackbar's effect is cancelled by the second
        assertEquals(second, vm.now.notice)
        vm.noticeShown(second.id)
        assertNull(vm.now.notice)
    }

    // ---- Delete ---------------------------------------------------------------------------

    @Test
    fun canDelete_onlyForSomeoneInNoGame() {
        val vm = newViewModel()
        assertTrue(vm.now.canDelete("o"))
        assertTrue(vm.now.canDelete("k"))
        assertFalse(vm.now.canDelete("a"))
        assertFalse(vm.now.canDelete("b"))
    }

    @Test
    fun delete_asksThenRemovesThePlayer() {
        val vm = newViewModel()
        vm.requestDelete("o")
        assertEquals(DeletePrompt("o", "Ottoline"), vm.now.deletePrompt)
        assertTrue("Ottoline" in vm.names) // nothing happens until they confirm
        vm.confirmDelete()
        assertNull(vm.now.deletePrompt)
        assertFalse("Ottoline" in vm.names)
        assertEquals(R.string.players_notice_deleted, vm.now.notice?.message)
        assertEquals("Ottoline", vm.now.notice?.argument)
    }

    @Test
    fun delete_cancelLeavesThePlayerAlone() {
        val vm = newViewModel()
        vm.requestDelete("o")
        vm.dismissDelete()
        assertNull(vm.now.deletePrompt)
        assertTrue("Ottoline" in vm.names)
    }

    @Test
    fun delete_ofSomeoneWhoHasPlayedIsRefusedAtOnceAndDeactivateIsOffered() {
        val vm = newViewModel()
        vm.requestDelete("a")
        assertTrue(vm.now.deletePrompt!!.refused)
        vm.confirmDelete() // nothing to confirm
        assertTrue("Augustina" in vm.names)
        vm.deactivateInstead()
        assertNull(vm.now.deletePrompt)
        assertFalse(vm.now.players.first { it.id == "a" }.active)
    }

    @Test
    fun delete_racedByAGameStartedMeanwhileTurnsIntoTheDeactivateOffer() {
        val vm = newViewModel()
        vm.requestDelete("o") // allowed at this moment…
        games.seedPending(
            PendingGame("p1", 2_000, 2_000, Selection.MANUAL, listOf(PlayerGoals("o", 0)), listOf(PlayerGoals("b", 0)), null),
        )
        vm.confirmDelete() // …but storage now says no
        val prompt = vm.now.deletePrompt!!
        assertTrue(prompt.refused)
        assertFalse(prompt.working)
        assertTrue("Ottoline" in vm.names)
        assertNull(vm.now.notice)
        vm.deactivateInstead()
        assertFalse(vm.now.players.first { it.id == "o" }.active)
    }

    @Test
    fun delete_ofSomeoneAlreadyGoneJustClosesTheQuestion() {
        val vm = newViewModel()
        vm.requestDelete("o")
        runBlocking { players.deletePlayer("o") }
        vm.confirmDelete()
        assertNull(vm.now.deletePrompt)
        assertNull(vm.now.notice)
    }

    @Test
    fun delete_failedWriteShowsANotice() {
        val vm = newViewModel()
        players.failWrites = true
        vm.requestDelete("o")
        vm.confirmDelete()
        assertNull(vm.now.deletePrompt)
        assertEquals(R.string.players_notice_delete_failed, vm.now.notice?.message)
        assertTrue("Ottoline" in vm.names)
    }

    @Test
    fun delete_cannotBeDismissedWhileWorking() {
        val vm = newViewModel()
        players.writeGate = CompletableDeferred()
        vm.requestDelete("o")
        vm.confirmDelete()
        assertTrue(vm.now.deletePrompt!!.working)
        vm.dismissDelete() // can't be closed mid-write
        assertNotNull(vm.now.deletePrompt)
        players.writeGate!!.complete(Unit)
        assertNull(vm.now.deletePrompt)
    }

    @Test
    fun delete_aSecondConfirmWhileWorkingDoesNothing() {
        val vm = newViewModel()
        players.writeGate = CompletableDeferred()
        vm.requestDelete("o")
        vm.confirmDelete()
        vm.confirmDelete() // a double tap: must not try to delete her twice
        players.writeGate!!.complete(Unit)
        assertNull(vm.now.deletePrompt)
        // One delete, one "deleted": a second try would have found her gone and said so.
        assertEquals(R.string.players_notice_deleted, vm.now.notice?.message)
        assertFalse("Ottoline" in vm.names)
    }

    // ---- Add with placement ------------------------------------------------------------------

    @Test
    fun add_opensThePlacementSheetInTheMiddleOfTheActiveRanking() {
        val vm = newViewModel()
        vm.startAdding()
        vm.setNewPlayerName("  Zephyra  ")
        vm.addPlayer()
        // Active, best first: Augustina (30), Ottoline (25), Bramwell (20). Kazimir is inactive.
        assertEquals(listOf("Augustina", "Ottoline", "Bramwell"), vm.now.ranking.map { it.name })
        assertEquals("Zephyra", vm.now.placing?.name)
        assertEquals(1, vm.now.placing?.position)
        assertTrue(players.added.isEmpty()) // nothing saved yet
    }

    @Test
    fun add_savesWithAStartingSkillBetweenTheNeighboursAtTheChosenPlace() {
        val vm = newViewModel()
        vm.startAdding()
        vm.setNewPlayerName("Zephyra")
        vm.addPlayer()
        vm.moveNewPlayer(0)
        val expected = startingMuAt(vm.now.ranking, 0)
        vm.saveNewPlayer()
        assertEquals(listOf("Zephyra" to expected), players.added)
        assertTrue(expected > 30.0) // above the best
        assertNull(vm.now.placing)
        assertFalse(vm.now.adding)
        assertEquals("", vm.now.newPlayerName)
        assertTrue("Zephyra" in vm.names)
        assertEquals(R.string.players_notice_added, vm.now.notice?.message)
        assertEquals("Zephyra", vm.now.notice?.argument)
    }

    @Test
    fun add_movesAreKeptInsideTheRanking() {
        val vm = newViewModel()
        vm.setNewPlayerName("Zephyra")
        vm.addPlayer()
        vm.moveNewPlayer(-4)
        assertEquals(0, vm.now.placing?.position)
        vm.moveNewPlayer(99)
        assertEquals(3, vm.now.placing?.position)
    }

    @Test
    fun add_cancelKeepsTheTypedName() {
        val vm = newViewModel()
        vm.startAdding()
        vm.setNewPlayerName("Zephyra")
        vm.addPlayer()
        vm.cancelNewPlayer()
        assertNull(vm.now.placing)
        assertEquals("Zephyra", vm.now.newPlayerName)
        assertTrue(players.added.isEmpty())
    }

    @Test
    fun add_aTakenNameIsRefusedIncludingInactivePlayers() {
        val vm = newViewModel()
        vm.setNewPlayerName("kazimir")
        vm.addPlayer()
        assertEquals("kazimir", vm.now.duplicateName)
        assertNull(vm.now.placing)
        vm.setNewPlayerName("kazimi")
        assertNull(vm.now.duplicateName)
    }

    @Test
    fun add_blankNameDoesNothingAndLongNamesAreCut() {
        val vm = newViewModel()
        vm.setNewPlayerName("   ")
        vm.addPlayer()
        assertNull(vm.now.placing)
        vm.setNewPlayerName("y".repeat(MAX_NAME_LENGTH + 5))
        assertEquals(MAX_NAME_LENGTH, vm.now.newPlayerName.length)
    }

    @Test
    fun add_failedWriteShowsANoticeAndClosesTheSheet() {
        val vm = newViewModel()
        players.gate = CompletableDeferred<Unit>().also { it.completeExceptionally(IllegalStateException("disk full")) }
        vm.setNewPlayerName("Zephyra")
        vm.addPlayer()
        vm.saveNewPlayer()
        assertNull(vm.now.placing)
        assertEquals(R.string.notice_player_save_failed, vm.now.notice?.message)
        assertEquals("Zephyra", vm.now.newPlayerName) // kept for another go
    }

    @Test
    fun cancelAdding_hidesTheFieldAndForgetsTheName() {
        val vm = newViewModel()
        vm.startAdding()
        vm.setNewPlayerName("Zephyra")
        vm.cancelAdding()
        assertFalse(vm.now.adding)
        assertEquals("", vm.now.newPlayerName)
    }

    // ---- Detail page --------------------------------------------------------------------------

    @Test
    fun openDetail_showsThatPlayersRecord() {
        val vm = newViewModel()
        vm.openDetail("a")
        assertTrue(vm.now.detailOpen)
        val detail = vm.now.detail!!
        assertEquals("Augustina", detail.standing.player.name)
        assertEquals(1, detail.standing.wins)
        assertEquals(1, detail.standing.gamesPlayed)
        assertEquals(1, detail.history?.points?.size)
    }

    @Test
    fun openDetail_ofSomeoneWithNoGamesHasAnEmptyRecordAndNoChartPoints() {
        val vm = newViewModel()
        vm.openDetail("o")
        assertEquals(0, vm.now.detail!!.standing.gamesPlayed)
        assertTrue(vm.now.detail!!.history!!.points.isEmpty())
    }

    @Test
    fun closeDetail_returnsToTheList() {
        val vm = newViewModel()
        vm.openDetail("a")
        vm.closeDetail()
        assertFalse(vm.now.detailOpen)
        assertNull(vm.now.detail)
        assertNull(savedState.get<String?>("players.openPlayerId"))
    }

    @Test
    fun openDetail_ofAMissingPlayerOpensNothingAndAsksToLeave() {
        val vm = newViewModel()
        vm.openDetail("nobody")
        assertFalse(vm.now.detailOpen)
        assertTrue(vm.now.leaveDetail)
        vm.leftDetail()
        assertFalse(vm.now.leaveDetail)
    }

    @Test
    fun theOpenPlayerDeletedMeanwhileClosesThePageAndAsksToLeave() {
        val vm = newViewModel()
        vm.openDetail("o")
        runBlocking { players.deletePlayer("o") }
        assertFalse(vm.now.detailOpen)
        assertNull(vm.now.detail)
        assertTrue(vm.now.leaveDetail)
        assertNull(savedState.get<String?>("players.openPlayerId"))
    }

    @Test
    fun theOpenPageSurvivesAProcessRestart() {
        newViewModel().openDetail("b")
        // Android kills the process and builds a new ViewModel around the saved bundle.
        val restarted = newViewModel()
        assertEquals("b", restarted.now.openId)
        assertEquals("Bramwell", restarted.now.detail?.standing?.player?.name)
    }

    @Test
    fun aRestoredPageForAPlayerWhoHasGoneIsClosedOnceLoaded() {
        val handle = SavedStateHandle(mapOf("players.openPlayerId" to "ghost"))
        val vm = newViewModel(handle)
        assertFalse(vm.now.detailOpen)
        assertTrue(vm.now.leaveDetail)
    }

    @Test
    fun theDetailFollowsARename() {
        val vm = newViewModel()
        vm.openDetail("o")
        vm.startRename("o")
        // A rename on the list isn't reachable from the page, but storage changes show anyway.
        vm.setRenameText("Ottolina")
        vm.commitRename("o")
        assertEquals("Ottolina", vm.now.detail?.standing?.player?.name)
    }
}
