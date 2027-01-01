package io.github.valnrys.teambayes.rankings

import io.github.valnrys.teambayes.data.FormResult
import io.github.valnrys.teambayes.data.RatingsRepository
import io.github.valnrys.teambayes.data.finalGame
import io.github.valnrys.teambayes.data.player
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.fakes.InMemoryGameRepository
import io.github.valnrys.teambayes.fakes.InMemoryPlayerRepository
import kotlinx.coroutines.Dispatchers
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
        mus: Map<String, Double> = emptyMap(),
    ): RankingsViewModel {
        val finals = games.mapIndexed { i, (a, b, outcome) ->
            finalGame("g$i", a, b, outcome, playedAt = i.toLong(), createdAt = i.toLong())
        }
        val gameRepo = InMemoryGameRepository(finalGames = finals)
        val playerRepo = InMemoryPlayerRepository(names.map { player(it, mus[it] ?: 25.0) }, games = gameRepo)
        return RankingsViewModel(RatingsRepository(playerRepo, gameRepo, dispatcher = dispatcher))
    }

    private val win = Triple(listOf("Ottoline"), listOf("Bramwell"), Outcome.A_WINS)

    @Test
    fun startsLoadingThenSettles() {
        val vm = viewModel(listOf("Ottoline", "Bramwell"), emptyList())
        assertFalse(vm.state.value.loading)
        assertTrue(vm.state.value.ranked.isEmpty())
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

    @Test
    fun playersWithNoFinalGamesAreSkippedEvenIfInactive() {
        val vm = viewModel(listOf("Ottoline", "Bramwell", "Kazimir"), listOf(win))
        val all = vm.state.value.ranked.map { it.standing.player.name } + vm.state.value.provisional.map { it.player.name }
        assertEquals(listOf("Bramwell", "Ottoline"), all.sorted())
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
}
