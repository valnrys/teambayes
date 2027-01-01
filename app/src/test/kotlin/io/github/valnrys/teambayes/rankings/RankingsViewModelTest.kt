package io.github.valnrys.teambayes.rankings

import io.github.valnrys.teambayes.data.FinalGame
import io.github.valnrys.teambayes.data.FormResult
import io.github.valnrys.teambayes.data.GameRepository
import io.github.valnrys.teambayes.data.RatingsRepository
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.data.finalGame
import io.github.valnrys.teambayes.data.player
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.fakes.InMemoryGameRepository
import io.github.valnrys.teambayes.fakes.InMemoryPlayerRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RankingsViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    /** Games are given oldest first; each is (Bibs, Non-bibs, outcome). */
    private fun viewModel(
        names: List<String>,
        games: List<Triple<List<String>, List<String>, Outcome>>,
        unscored: Set<Int> = emptySet(),
        mus: Map<String, Double> = emptyMap(),
        inactive: Set<String> = emptySet(),
        failedReads: Int = 0,
        ratingsDispatcher: CoroutineDispatcher = dispatcher,
    ): RankingsViewModel {
        val finals = games.mapIndexed { i, (a, b, outcome) ->
            finalGame("g$i", a, b, outcome, playedAt = i.toLong(), createdAt = i.toLong(), score = if (i in unscored) null else Score(0, 0))
        }
        val gameRepo = FlakyGames(InMemoryGameRepository(finalGames = finals), failedReads)
        val stored = names.map { player(it, mus[it] ?: 25.0).copy(active = it !in inactive) }
        val playerRepo = InMemoryPlayerRepository(stored, games = gameRepo.inner)
        return RankingsViewModel(RatingsRepository(playerRepo, gameRepo, dispatcher = ratingsDispatcher), gameRepo)
    }

    /** Games storage whose first [failures] reads of the final games fail, then work. */
    private class FlakyGames(val inner: InMemoryGameRepository, private var failures: Int) : GameRepository by inner {
        override val finalGames: Flow<List<FinalGame>> = flow {
            if (failures > 0) {
                failures--
                error("Read failed")
            }
            emitAll(inner.finalGames)
        }
    }

    private val win = Triple(listOf("Ottoline"), listOf("Bramwell"), Outcome.A_WINS)

    @Test
    fun startsLoadingThenSettles() {
        // The replay runs on its own dispatcher, held until the test lets it go.
        val replay = StandardTestDispatcher(dispatcher.scheduler)
        val vm = viewModel(listOf("Ottoline", "Bramwell"), emptyList(), ratingsDispatcher = replay)
        assertTrue(vm.state.value.loading)
        dispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.state.value.loading)
        assertTrue(vm.state.value.ranked.isEmpty())
    }

    @Test
    fun aFailedReadShowsTheErrorThenRecoversWithoutARestart() {
        val vm = viewModel(listOf("Ottoline", "Bramwell"), listOf(win, win, win), failedReads = 2)
        assertTrue(vm.state.value.failed)
        assertTrue(vm.state.value.ranked.isEmpty())
        // Watching again after a pause: the second try fails too, the third works.
        dispatcher.scheduler.advanceUntilIdle()
        assertFalse(vm.state.value.failed)
        assertEquals(2, vm.state.value.ranked.size)
    }

    @Test
    fun threeGamesRanksAPlayerAndFewerLeavesThemProvisional() {
        val vm = viewModel(listOf("Ottoline", "Bramwell", "Zephyra"), listOf(win, win, win, Triple(listOf("Zephyra"), listOf("Bramwell"), Outcome.DRAW)))
        val state = vm.state.value
        assertEquals(listOf("Bramwell", "Ottoline"), state.ranked.map { it.standing.player.name }.sorted())
        assertEquals(listOf("Zephyra"), state.provisional.map { it.player.name })
        assertEquals(1, state.provisional.single().gamesPlayed)
        assertEquals(listOf(1, 2), state.ranked.map { it.rank })
    }

    private val RankingsViewModel.everyone
        get() = state.value.ranked.map { it.standing.player.name } + state.value.provisional.map { it.player.name }

    @Test
    fun playersWithNoFinalGamesAreSkippedActiveOrNot() {
        val vm = viewModel(listOf("Ottoline", "Bramwell", "Kazimir", "Zephyra"), listOf(win), inactive = setOf("Kazimir"))
        assertEquals(listOf("Bramwell", "Ottoline"), vm.everyone.sorted())
    }

    @Test
    fun anInactivePlayerWithGamesIsStillListed() {
        // As in the web version: deactivating takes someone off match day's roster, not out of the record.
        val vm = viewModel(listOf("Ottoline", "Bramwell"), listOf(win, win, win), inactive = setOf("Bramwell"))
        assertEquals(listOf("Bramwell", "Ottoline"), vm.everyone.sorted())
    }

    @Test
    fun rankedAreHighestSkillFirst() {
        val vm = viewModel(
            listOf("Ottoline", "Bramwell"),
            listOf(win, win, win),
            mus = mapOf("Ottoline" to 20.0, "Bramwell" to 30.0),
        )
        val skills = vm.state.value.ranked.map { it.standing.skill }
        assertEquals(skills.sortedDescending(), skills)
        assertEquals(2, skills.size)
    }

    @Test
    fun formIsOldestFirstAndCappedAtFive() {
        val loss = Triple(listOf("Ottoline"), listOf("Bramwell"), Outcome.B_WINS)
        val draw = Triple(listOf("Ottoline"), listOf("Bramwell"), Outcome.DRAW)
        val vm = viewModel(listOf("Ottoline", "Bramwell"), listOf(win, win, win, loss, draw, win, loss))
        val ottoline = vm.state.value.ranked.single { it.standing.player.name == "Ottoline" }.standing
        assertEquals(listOf(FormResult.WIN, FormResult.LOSS, FormResult.DRAW, FormResult.WIN, FormResult.LOSS), ottoline.form)
        assertEquals(7, ottoline.gamesPlayed)
        assertEquals(4, ottoline.wins)
    }

    @Test
    fun rankingsStateOfWithNoStandingsIsEmptyAndLoaded() {
        val state = rankingsStateOf(emptyList())
        assertFalse(state.loading)
        assertTrue(state.ranked.isEmpty() && state.provisional.isEmpty())
    }

    @Test
    fun theGoalsNoteIsOffWhenEveryGameHasAScore() {
        val vm = viewModel(listOf("Ottoline", "Bramwell"), listOf(win, win, win))
        assertFalse(vm.state.value.someScoresUnrecorded)
    }

    @Test
    fun theGoalsNoteIsOnWhenAnyGameLacksAScore() {
        val vm = viewModel(listOf("Ottoline", "Bramwell"), listOf(win, win, win), unscored = setOf(1))
        assertTrue(vm.state.value.someScoresUnrecorded)
        assertEquals(2, vm.state.value.ranked.size)
    }

    @Test
    fun theGoalsNoteFollowsStorage() = kotlinx.coroutines.test.runTest(dispatcher) {
        val repo = InMemoryGameRepository(finalGames = listOf(finalGame("g0", listOf("Ottoline"), listOf("Bramwell"), Outcome.A_WINS, score = null)))
        val players = InMemoryPlayerRepository(listOf(player("Ottoline"), player("Bramwell")), games = repo)
        val vm = RankingsViewModel(RatingsRepository(players, repo, dispatcher = dispatcher), repo)
        assertTrue(vm.state.value.someScoresUnrecorded)
        repo.deleteFinalGame("g0")
        assertFalse(vm.state.value.someScoresUnrecorded)
    }
}
