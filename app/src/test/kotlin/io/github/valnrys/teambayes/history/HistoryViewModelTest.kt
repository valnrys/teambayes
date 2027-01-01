package io.github.valnrys.teambayes.history

import androidx.lifecycle.SavedStateHandle
import io.github.valnrys.teambayes.R
import io.github.valnrys.teambayes.data.FinalGame
import io.github.valnrys.teambayes.data.GameSource
import io.github.valnrys.teambayes.data.PlayerGoals
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.data.Team
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.fakes.InMemoryGameRepository
import io.github.valnrys.teambayes.fakes.InMemoryPlayerRepository
import io.github.valnrys.teambayes.matchday.toPlayedAt
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** [HistoryViewModel] on the laptop, with storage replaced by in-memory fakes. */
@OptIn(ExperimentalCoroutinesApi::class)
class HistoryViewModelTest {

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val zone = ZoneId.of("Europe/London")
    private val clock = Clock.fixed(Instant.parse("2026-11-17T09:00:00Z"), zone)
    private val today = LocalDate.of(2026, 11, 17)

    private val players = listOf(
        StoredPlayer("o", "Ottoline", true, 25.0, 0),
        StoredPlayer("b", "Bramwell", true, 25.0, 0),
        StoredPlayer("z", "Zephyra", true, 25.0, 0),
        StoredPlayer("k", "Kazimir", true, 25.0, 0),
        StoredPlayer("a", "Augustina", false, 25.0, 0),
    )

    private fun day(d: Int) = LocalDate.of(2026, 11, d).toPlayedAt(zone)

    /** Ottoline (2 goals) and Bramwell v Zephyra (1 goal): 2–1 to the Bibs. */
    private fun game(id: String, playedAt: Long, createdAt: Long = 0) = FinalGame(
        id = id, playedAt = playedAt, createdAt = createdAt, selection = Selection.GENERATED,
        source = GameSource.APP, outcome = Outcome.A_WINS, score = Score(2, 1),
        teamA = listOf(PlayerGoals("o", 2), PlayerGoals("b", 0)),
        teamB = listOf(PlayerGoals("z", 1)),
    )

    private val games = InMemoryGameRepository(listOf(game("old", day(7)), game("new", day(14))))
    private val playerRepo = InMemoryPlayerRepository(players, games = games)
    private val handle = SavedStateHandle()

    private fun viewModel(handle: SavedStateHandle = this.handle) = HistoryViewModel(playerRepo, games, handle, clock)

    private val HistoryViewModel.ui get() = state.value

    @Test
    fun `games come newest first with names, inactive players included`() {
        val vm = viewModel()
        assertFalse(vm.ui.loading)
        assertEquals(listOf("new", "old"), vm.ui.games.map { it.id })
        assertEquals(LocalDate.of(2026, 11, 14), vm.ui.games.first().date)
        assertEquals(listOf("Bramwell", "Ottoline"), vm.ui.games.first().teamA.map { it.name })
        assertEquals(2, vm.ui.games.first().teamA.first { it.id == "o" }.goals)
    }

    @Test
    fun `games on the same day come newest entered first`() {
        val same = InMemoryGameRepository(listOf(game("first", day(14), createdAt = 1), game("second", day(14), createdAt = 2)))
        val vm = HistoryViewModel(playerRepo, same, SavedStateHandle(), clock)
        assertEquals(listOf("second", "first"), vm.ui.games.map { it.id })
    }

    @Test
    fun `with no games the list is empty and not loading`() {
        val vm = HistoryViewModel(playerRepo, InMemoryGameRepository(), SavedStateHandle(), clock)
        assertFalse(vm.ui.loading)
        assertTrue(vm.ui.games.isEmpty())
    }

    @Test
    fun `opening a game starts an unchanged edit`() {
        val vm = viewModel()
        vm.openEdit("new")
        val editing = vm.ui.editing!!
        assertEquals("new", editing.draft.gameId)
        assertFalse(editing.changed)
    }

    @Test
    fun `opening a game that is not there shows a notice and stays on the list`() {
        val vm = viewModel()
        vm.openEdit("nope")
        assertNull(vm.ui.editing)
        assertEquals(R.string.history_notice_game_gone, vm.ui.notice?.message)
    }

    @Test
    fun `saving with nothing changed does nothing`() {
        val vm = viewModel()
        vm.openEdit("new")
        vm.save()
        assertTrue(games.updatedFinals.isEmpty())
    }

    @Test
    fun `a goal change saves the new score and winner, then returns to the list`() {
        val vm = viewModel()
        vm.openEdit("new")
        vm.changeGoals("z", +1)
        vm.changeGoals("z", +1)
        vm.save()
        val edit = games.updatedFinals.single()
        assertEquals("new", edit.id)
        assertEquals(Score(2, 3), edit.score)
        assertEquals(Outcome.B_WINS, edit.outcome)
        assertEquals(day(14), edit.playedAt)
        assertNull(vm.ui.editing)
        assertEquals(R.string.history_notice_saved, vm.ui.notice?.message)
        assertEquals(Outcome.B_WINS, vm.ui.games.first { it.id == "new" }.outcome)
    }

    @Test
    fun `changing the day stores local noon of that day`() {
        val vm = viewModel()
        vm.openEdit("new")
        vm.setDate(LocalDate.of(2026, 11, 10))
        vm.save()
        assertEquals(day(10), games.updatedFinals.single().playedAt)
    }

    @Test
    fun `a future day is refused`() {
        val vm = viewModel()
        vm.openEdit("new")
        vm.setDate(today.plusDays(1))
        assertFalse(vm.ui.editing!!.changed)
        vm.setDate(today)
        assertTrue(vm.ui.editing!!.changed)
    }

    @Test
    fun `players can move, leave and join, inactive ones included`() {
        val vm = viewModel()
        vm.openEdit("new")
        vm.movePlayer("b")
        vm.removePlayer("z")
        vm.startAdding(Team.B)
        assertEquals(Team.B, vm.ui.editing!!.addingTo)
        vm.addPlayer("a")
        val draft = vm.ui.editing!!.draft
        assertNull(vm.ui.editing!!.addingTo)
        assertEquals(listOf("o"), draft.teamA)
        assertEquals(listOf("b", "a"), draft.teamB)
        vm.save()
        val edit = games.updatedFinals.single()
        assertEquals(listOf("o"), edit.teamA.map { it.playerId })
        assertEquals(listOf("b", "a"), edit.teamB.map { it.playerId })
    }

    @Test
    fun `adding an unknown player is ignored`() {
        val vm = viewModel()
        vm.openEdit("new")
        vm.startAdding(Team.A)
        vm.addPlayer("ghost")
        assertFalse(vm.ui.editing!!.changed)
    }

    @Test
    fun `an empty side cannot be saved`() {
        val vm = viewModel()
        vm.openEdit("new")
        vm.removePlayer("z")
        assertEquals(EditProblem.NO_NON_BIBS, vm.ui.editing!!.draft.problem(vm.ui.today))
        vm.save()
        assertTrue(games.updatedFinals.isEmpty())
        assertNotNull(vm.ui.editing)
    }

    @Test
    fun `adjusting the score saves the typed score and the winner follows`() {
        val vm = viewModel()
        vm.openEdit("new")
        vm.toggleAdjustScore()
        vm.setTypedScore(Team.A, "-1")
        vm.setTypedScore(Team.B, "")
        vm.save()
        val edit = games.updatedFinals.single()
        assertEquals(Score(1, 0), edit.score)
        assertEquals(Outcome.A_WINS, edit.outcome)
    }

    @Test
    fun `back asks about discarding only when something changed`() {
        val vm = viewModel()
        vm.openEdit("new")
        vm.back()
        assertNull(vm.ui.editing)
        assertFalse(vm.ui.discardPrompt)

        vm.openEdit("new")
        vm.changeGoals("o", +1)
        vm.back()
        assertTrue(vm.ui.discardPrompt)
        assertNotNull(vm.ui.editing)
        vm.dismissDiscard()
        assertFalse(vm.ui.discardPrompt)
        assertNotNull(vm.ui.editing)
        vm.back()
        vm.confirmDiscard()
        assertNull(vm.ui.editing)
        assertTrue(games.updatedFinals.isEmpty())
    }

    @Test
    fun `a failed save keeps the edit and says so, and a retry works`() {
        val vm = viewModel()
        vm.openEdit("new")
        vm.changeGoals("o", +1)
        games.failFinalWrites = true
        vm.save()
        assertEquals(R.string.history_notice_save_failed, vm.ui.notice?.message)
        assertFalse(vm.ui.busy)
        assertTrue(vm.ui.editing!!.changed)
        games.failFinalWrites = false
        vm.save()
        assertEquals(1, games.updatedFinals.size)
        assertNull(vm.ui.editing)
    }

    @Test
    fun `a second save while one is running is ignored`() = runTest {
        val vm = viewModel()
        vm.openEdit("new")
        vm.changeGoals("o", +1)
        val gate = CompletableDeferred<Unit>()
        games.writeGate = gate
        vm.save()
        assertTrue(vm.ui.busy)
        vm.save()
        vm.changeGoals("o", +1) // controls wait too
        gate.complete(Unit)
        assertEquals(1, games.updatedFinals.size)
        assertEquals(3, games.updatedFinals.single().teamA.first { it.playerId == "o" }.goals)
        assertFalse(vm.ui.busy)
    }

    @Test
    fun `deleting asks first, then removes the game and returns to the list`() {
        val vm = viewModel()
        vm.openEdit("new")
        vm.askDelete()
        assertTrue(vm.ui.deletePrompt)
        vm.dismissDelete()
        assertTrue(games.deletedFinals.isEmpty())
        vm.askDelete()
        vm.confirmDelete()
        assertEquals(listOf("new"), games.deletedFinals)
        assertNull(vm.ui.editing)
        assertEquals(listOf("old"), vm.ui.games.map { it.id })
        assertEquals(R.string.history_notice_deleted, vm.ui.notice?.message)
    }

    @Test
    fun `delete cannot go ahead without the question`() {
        val vm = viewModel()
        vm.openEdit("new")
        vm.confirmDelete()
        assertTrue(games.deletedFinals.isEmpty())
    }

    @Test
    fun `a failed delete keeps the edit and says so`() {
        val vm = viewModel()
        vm.openEdit("new")
        vm.askDelete()
        games.failFinalWrites = true
        vm.confirmDelete()
        assertEquals(R.string.history_notice_delete_failed, vm.ui.notice?.message)
        assertNotNull(vm.ui.editing)
        assertFalse(vm.ui.busy)
        assertEquals(2, vm.ui.games.size)
    }

    @Test
    fun `a game deleted elsewhere mid-edit closes the edit with a notice`() = runTest {
        val vm = viewModel()
        vm.openEdit("new")
        vm.changeGoals("o", +1)
        games.deleteFinalGame("new")
        assertNull(vm.ui.editing)
        assertEquals(R.string.history_notice_game_gone, vm.ui.notice?.message)
        assertNull(handle.get<String>(SavedEdit.KEY_GAME_ID))
    }

    @Test
    fun `an edit in progress is restored from the saved state`() {
        val first = viewModel()
        first.openEdit("new")
        first.changeGoals("z", +1)
        first.toggleAdjustScore()
        first.setTypedScore(Team.A, "5")
        first.movePlayer("b")

        val second = viewModel(handle) // the process came back with the same saved state
        val restored = second.ui.editing!!
        assertEquals(first.ui.editing!!.draft, restored.draft)
        assertTrue(restored.changed) // checked against storage once it has loaded
        second.back()
        assertTrue(second.ui.discardPrompt)
    }

    @Test
    fun `a restored edit of a game that has gone closes with a notice`() = runTest {
        val first = viewModel()
        first.openEdit("new")
        games.deleteFinalGame("new")
        // The first ViewModel already closed; put the edit back as if the process died first.
        SavedEdit.writeTo(handle, GameDraft("new", LocalDate.of(2026, 11, 14), listOf("o"), listOf("z")))
        val second = viewModel(handle)
        assertNull(second.ui.editing)
        assertEquals(R.string.history_notice_game_gone, second.ui.notice?.message)
    }

    @Test
    fun `leaving the edit clears the saved state`() {
        val vm = viewModel()
        vm.openEdit("new")
        assertEquals("new", handle.get<String>(SavedEdit.KEY_GAME_ID))
        vm.back()
        assertNull(SavedEdit.readFrom(handle))
    }

    @Test
    fun `the notice clears once shown`() {
        val vm = viewModel()
        vm.openEdit("nope")
        vm.noticeShown(vm.ui.notice!!.id)
        assertNull(vm.ui.notice?.message)
    }

    // ---- review fixes ----

    /** A clock a test can move forward. */
    private class MovableClock(var now: Instant, private val zone: ZoneId) : Clock() {
        override fun getZone(): ZoneId = zone
        override fun withZone(zone: ZoneId): Clock = MovableClock(now, zone)
        override fun instant(): Instant = now
    }

    @Test
    fun `today moves on when the app stays open past midnight`() {
        val moving = MovableClock(Instant.parse("2026-11-17T20:00:00Z"), zone)
        val vm = HistoryViewModel(playerRepo, games, SavedStateHandle(), moving)
        vm.openEdit("new")
        moving.now = Instant.parse("2026-11-18T08:00:00Z") // the next morning
        vm.refreshToday()
        assertEquals(LocalDate.of(2026, 11, 18), vm.ui.today)
        vm.setDate(LocalDate.of(2026, 11, 18))
        assertEquals(LocalDate.of(2026, 11, 18), vm.ui.editing!!.draft.date)
        vm.save()
        assertEquals(day(18), games.updatedFinals.single().playedAt)
    }

    @Test
    fun `save uses today as of the save, not as of when the screen opened`() {
        val moving = MovableClock(Instant.parse("2026-11-17T20:00:00Z"), zone)
        val vm = HistoryViewModel(playerRepo, games, SavedStateHandle(), moving)
        vm.openEdit("new")
        vm.setDate(LocalDate.of(2026, 11, 17))
        moving.now = Instant.parse("2026-11-18T01:00:00Z")
        vm.save()
        assertEquals(1, games.updatedFinals.size)
        assertEquals(LocalDate.of(2026, 11, 18), vm.ui.today)
    }

    @Test
    fun `a game saved at another time of day keeps its place when only a goal changes`() {
        val early = day(14) - 5 * 3_600_000L
        val repo = InMemoryGameRepository(listOf(game("early", early)))
        val vm = HistoryViewModel(playerRepo, repo, SavedStateHandle(), clock)
        vm.openEdit("early")
        vm.changeGoals("b", +1)
        vm.save()
        assertEquals(early, repo.updatedFinals.single().playedAt)
    }

    @Test
    fun `a winner that disagrees with a stored 0-0 is kept through an unrelated edit`() {
        val imported = game("imp", day(14)).copy(
            outcome = Outcome.B_WINS, score = Score(0, 0),
            teamA = listOf(PlayerGoals("o", 0), PlayerGoals("b", 0)), teamB = listOf(PlayerGoals("z", 0)),
        )
        val repo = InMemoryGameRepository(listOf(imported))
        val saved = SavedStateHandle()
        val vm = HistoryViewModel(playerRepo, repo, saved, clock)
        vm.openEdit("imp")
        assertEquals(Outcome.B_WINS, vm.ui.editing!!.draft.result.winner) // what will be saved is what's shown
        vm.movePlayer("b")

        val restored = HistoryViewModel(playerRepo, repo, saved, clock) // after a restart
        assertEquals(Outcome.B_WINS, restored.ui.editing!!.draft.result.winner)
        restored.save()
        val edit = repo.updatedFinals.single()
        assertEquals(Outcome.B_WINS, edit.outcome)
        assertEquals(Score(0, 0), edit.score)
    }

    @Test
    fun `back on a just-restored edit still asks before discarding`() {
        val session = EditSession(GameDraft("new", LocalDate.of(2026, 11, 14), listOf("o"), listOf("z")), original = null)
        assertTrue(session.changed)
    }

    @Test
    fun `a restored edit that matches storage once read counts as unchanged`() {
        val first = viewModel()
        first.openEdit("new")
        val second = viewModel(handle)
        assertFalse(second.ui.editing!!.changed) // storage has loaded and it matches
    }

    @Test
    fun `a restored edit asks before discarding while storage hasn't been read yet`() {
        viewModel().openEdit("new")
        // Storage that never answers: the restored edit has nothing to compare against.
        val silent = object : io.github.valnrys.teambayes.data.GameRepository by games {
            override val finalGames = kotlinx.coroutines.flow.flow<List<io.github.valnrys.teambayes.data.FinalGame>> {
                kotlinx.coroutines.awaitCancellation()
            }
        }
        val restored = HistoryViewModel(playerRepo, silent, handle, clock)
        assertTrue(restored.ui.editing!!.changed)
        restored.back()
        assertTrue("Can't tell if anything changed, so it asks", restored.ui.discardPrompt)
    }

    @Test
    fun `a player deleted while being added to an edit is dropped with a notice`() {
        val playerFlow = InMemoryPlayerRepository(players, games = games)
        val vm = HistoryViewModel(playerFlow, games, SavedStateHandle(), clock)
        vm.openEdit("new")
        vm.startAdding(Team.B)
        vm.addPlayer("k")
        assertTrue("k" in vm.ui.editing!!.draft.teamB)
        kotlinx.coroutines.runBlocking { playerFlow.deletePlayer("k") }
        assertFalse("k" in vm.ui.editing!!.draft.everyone)
        assertEquals(R.string.history_notice_player_gone, vm.ui.notice?.message)
        assertFalse(vm.ui.editing!!.changed)
        vm.save()
        assertTrue(games.updatedFinals.isEmpty()) // nothing differs from the stored game now
    }

    @Test
    fun `the same notice twice in a row is a new notice each time`() {
        val vm = viewModel()
        vm.openEdit("nope")
        val first = vm.ui.notice!!
        vm.noticeShown(first.id)
        vm.openEdit("nope")
        val second = vm.ui.notice!!
        assertEquals(first.message, second.message)
        assertTrue(second.id != first.id)
    }

    @Test
    fun `clearing an old notice leaves a newer one alone`() {
        val vm = viewModel()
        vm.openEdit("nope")
        val old = vm.ui.notice!!
        vm.openEdit("nope")
        vm.noticeShown(old.id)
        assertNotNull(vm.ui.notice)
    }

    @Test
    fun `moving a player across and back is not a change`() {
        val vm = viewModel()
        vm.openEdit("new")
        vm.movePlayer("o")
        assertTrue(vm.ui.editing!!.changed)
        vm.movePlayer("o")
        assertFalse(vm.ui.editing!!.changed)
        vm.back()
        assertNull(vm.ui.editing)
        assertFalse(vm.ui.discardPrompt)
    }

    @Test
    fun `removing a player with no goals and adding them back is not a change`() {
        val vm = viewModel()
        vm.openEdit("new")
        vm.removePlayer("b")
        assertTrue(vm.ui.editing!!.changed)
        vm.startAdding(Team.A)
        vm.addPlayer("b")
        assertFalse(vm.ui.editing!!.changed)
    }

    @Test
    fun `the time zone is read when needed, not captured at the start`() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val shifting = object : Clock() {
            var z: ZoneId = ZoneId.of("Europe/London")
            override fun getZone() = z
            override fun withZone(zone: ZoneId): Clock = this
            override fun instant(): Instant = Instant.parse("2026-11-17T09:00:00Z")
        }
        val vm = HistoryViewModel(playerRepo, games, SavedStateHandle(), shifting)
        shifting.z = tokyo // the phone travelled while the app stayed open
        vm.openEdit("new")
        vm.setDate(LocalDate.of(2026, 11, 10))
        vm.save()
        assertEquals(LocalDate.of(2026, 11, 10).toPlayedAt(tokyo), games.updatedFinals.single().playedAt)
    }

    @Test
    fun `a failed read says so on the list until a read works`() = runTest {
        var reads = 0
        val flaky = object : io.github.valnrys.teambayes.data.GameRepository by games {
            override val finalGames = kotlinx.coroutines.flow.flow {
                reads++
                if (reads <= 2) error("Read failed")
                emitAll(games.finalGames)
            }
        }
        val vm = HistoryViewModel(playerRepo, flaky, SavedStateHandle(), clock)
        assertTrue(vm.ui.games.isEmpty())
        assertFalse(vm.ui.loading)
        assertTrue("Not 'no games': the screen shows the problem instead", vm.ui.failed)
        assertNull("No snackbar: the message stays on the list", vm.ui.notice)

        testScheduler.advanceTimeBy(1_100) // first retry fails again: still failed
        assertTrue(vm.ui.failed)
        testScheduler.advanceTimeBy(2_100) // second retry succeeds
        assertEquals(listOf("new", "old"), vm.ui.games.map { it.id })
        assertFalse(vm.ui.failed)
    }

    // ---- a game whose score was never recorded ----

    /** Imported: Ottoline and Bramwell beat Zephyra on 7 November, no score, no goals. */
    private val unscored = game("imp", day(7)).copy(
        selection = Selection.UNKNOWN, source = GameSource.IMPORT, outcome = Outcome.A_WINS, score = null,
        teamA = listOf(PlayerGoals("o", 0), PlayerGoals("b", 0)), teamB = listOf(PlayerGoals("z", 0)),
    )

    private fun withUnscored(handle: SavedStateHandle = SavedStateHandle()): Pair<InMemoryGameRepository, HistoryViewModel> {
        val repo = InMemoryGameRepository(listOf(unscored, game("new", day(14))))
        return repo to HistoryViewModel(playerRepo, repo, handle, clock)
    }

    @Test
    fun `the list shows an imported game with no score and a played game with one`() {
        val (_, vm) = withUnscored()
        val imported = vm.ui.games.first { it.id == "imp" }
        assertNull(imported.score)
        assertTrue(imported.imported)
        assertEquals(Outcome.A_WINS, imported.outcome)
        val played = vm.ui.games.first { it.id == "new" }
        assertEquals(Score(2, 1), played.score)
        assertFalse(played.imported)
    }

    @Test
    fun `opening an unscored game shows its winner and nothing changed`() {
        val (_, vm) = withUnscored()
        vm.openEdit("imp")
        val session = vm.ui.editing!!
        assertEquals(Outcome.A_WINS, session.draft.unrecordedWinner)
        assertFalse(session.changed)
        assertFalse(session.canRemoveScore)
    }

    @Test
    fun `adding a goal and saving keeps the winner and stores no score`() {
        val (repo, vm) = withUnscored()
        vm.openEdit("imp")
        vm.changeGoals("z", +1)
        vm.save()
        val edit = repo.updatedFinals.single()
        assertNull(edit.score)
        assertEquals(Outcome.A_WINS, edit.outcome)
        assertEquals(1, edit.teamB.single().goals)
        val card = vm.ui.games.first { it.id == "imp" }
        assertNull(card.score)
        assertEquals(Outcome.A_WINS, card.outcome)
    }

    @Test
    fun `changing only the winner is a change that saves`() {
        val (repo, vm) = withUnscored()
        vm.openEdit("imp")
        vm.setUnrecordedWinner(Outcome.DRAW)
        assertTrue(vm.ui.editing!!.changed)
        vm.save()
        assertEquals(Outcome.DRAW, repo.updatedFinals.single().outcome)
        assertNull(repo.updatedFinals.single().score)
        assertEquals(R.string.history_notice_saved, vm.ui.notice?.message)
    }

    @Test
    fun `adding the final score saves it and the winner follows it`() {
        val (repo, vm) = withUnscored()
        vm.openEdit("imp")
        vm.addFinalScore()
        assertTrue(vm.ui.editing!!.canRemoveScore)
        vm.setTypedScore(Team.A, "1")
        vm.setTypedScore(Team.B, "3")
        vm.save()
        val edit = repo.updatedFinals.single()
        assertEquals(Score(1, 3), edit.score)
        assertEquals(Outcome.B_WINS, edit.outcome)
        assertEquals(Score(1, 3), vm.ui.games.first { it.id == "imp" }.score)
    }

    @Test
    fun `once saved with a score there is no way back to not recorded`() {
        val (_, vm) = withUnscored()
        vm.openEdit("imp")
        vm.addFinalScore()
        vm.setTypedScore(Team.A, "2")
        vm.save()
        vm.openEdit("imp")
        val session = vm.ui.editing!!
        assertTrue(session.draft.scoreRecorded)
        assertFalse(session.canRemoveScore)
        vm.removeScore()
        assertTrue(vm.ui.editing!!.draft.scoreRecorded)
    }

    @Test
    fun `adding the final score can be undone before saving`() {
        val (repo, vm) = withUnscored()
        vm.openEdit("imp")
        vm.addFinalScore()
        vm.removeScore()
        assertFalse(vm.ui.editing!!.draft.scoreRecorded)
        // The tally was 0 – 0, so the winner on screen became a draw: a change from Bibs won.
        assertEquals(Outcome.DRAW, vm.ui.editing!!.draft.unrecordedWinner)
        vm.setUnrecordedWinner(Outcome.A_WINS)
        assertFalse(vm.ui.editing!!.changed)
        vm.save()
        assertTrue(repo.updatedFinals.isEmpty())
    }

    @Test
    fun `storage refuses a null score over a known one, and the screen says it couldn't save`() {
        val repo = InMemoryGameRepository(listOf(game("new", day(14))))
        val handle = SavedStateHandle()
        // A saved edit claiming the stored scored game has no score (a stale bundle, say).
        SavedEdit.writeTo(handle, GameDraft("new", LocalDate.of(2026, 11, 14), listOf("o", "b"), listOf("z"), unrecordedWinner = Outcome.A_WINS))
        val vm = HistoryViewModel(playerRepo, repo, handle, clock)
        assertTrue(vm.ui.editing!!.changed)
        vm.save()
        assertTrue(repo.updatedFinals.isEmpty())
        assertEquals(R.string.history_notice_save_failed, vm.ui.notice?.message)
        assertNotNull(vm.ui.editing)
        assertFalse(vm.ui.busy)
    }

    @Test
    fun `an unscored edit in progress is restored from the saved state`() {
        val saved = SavedStateHandle()
        val (_, first) = withUnscored(saved)
        first.openEdit("imp")
        first.setUnrecordedWinner(Outcome.B_WINS)
        first.changeGoals("o", +1)
        val (repo, second) = withUnscored(saved)
        val restored = second.ui.editing!!
        assertEquals(first.ui.editing!!.draft, restored.draft)
        assertEquals(Outcome.B_WINS, restored.draft.unrecordedWinner)
        assertTrue(restored.changed)
        second.save()
        assertEquals(Outcome.B_WINS, repo.updatedFinals.single().outcome)
        assertNull(repo.updatedFinals.single().score)
    }

    @Test
    fun `a failed save of an unscored game keeps the edit and a retry works`() {
        val (repo, vm) = withUnscored()
        vm.openEdit("imp")
        vm.setUnrecordedWinner(Outcome.B_WINS)
        repo.failFinalWrites = true
        vm.save()
        assertEquals(R.string.history_notice_save_failed, vm.ui.notice?.message)
        assertEquals(Outcome.B_WINS, vm.ui.editing!!.draft.unrecordedWinner)
        repo.failFinalWrites = false
        vm.save()
        assertEquals(Outcome.B_WINS, repo.updatedFinals.single().outcome)
    }

    @Test
    fun `the winner choice waits while a save is running`() = runTest {
        val (repo, vm) = withUnscored()
        vm.openEdit("imp")
        vm.setUnrecordedWinner(Outcome.DRAW)
        val gate = CompletableDeferred<Unit>()
        repo.writeGate = gate
        vm.save()
        vm.setUnrecordedWinner(Outcome.B_WINS)
        vm.addFinalScore()
        gate.complete(Unit)
        assertEquals(Outcome.DRAW, repo.updatedFinals.single().outcome)
        assertNull(repo.updatedFinals.single().score)
    }
}
