package io.github.valnrys.teambayes.data

import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.fakes.InMemoryGameRepository
import io.github.valnrys.teambayes.fakes.InMemoryPlayerRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Players and final games are two separate queries, and either can report a change first.
 * These tests make the player list run ahead of the games, the order that used to crash
 * the replay, and check that every ratings flow waits for the pair to fit together.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RatingsSkewTest {

    private val game = finalGame("g1", listOf("Ottoline"), listOf("Bramwell"), Outcome.A_WINS, playedAt = 1)

    @Test
    fun gamesFitPlayers_onlyWhenEveryNamedPlayerIsKnown() {
        val both = listOf(player("Ottoline"), player("Bramwell"))
        assertTrue(gamesFitPlayers(both, listOf(game)))
        assertFalse(gamesFitPlayers(both.take(1), listOf(game)))
        assertTrue(gamesFitPlayers(emptyList(), emptyList()))
    }

    @Test
    fun aPlayerDeletedBeforeTheirGameIsSkippedNotReplayed() = runTest(UnconfinedTestDispatcher()) {
        val games = InMemoryGameRepository(listOf(game))
        // No link to the games, so this fake lets the player go while a game still names
        // them: exactly what the player query reports when it runs ahead.
        val players = InMemoryPlayerRepository(listOf(player("Ottoline"), player("Bramwell")))
        val ratings = RatingsRepository(players, games, dispatcher = UnconfinedTestDispatcher(testScheduler))

        val standings = mutableListOf<List<PlayerStanding>>()
        val rosters = mutableListOf<List<RatedPlayer>>()
        val histories = mutableListOf<PlayerRatingHistory?>()
        val jobs = listOf(
            ratings.standings.onEach { standings += it }.launchIn(backgroundScope),
            ratings.roster.onEach { rosters += it }.launchIn(backgroundScope),
            ratings.ratingHistory("Bramwell").onEach { histories += it }.launchIn(backgroundScope),
        )

        players.deletePlayer("Ottoline") // the players query reports first…
        assertEquals("Nothing new until the games catch up", 1, standings.size)
        games.deleteFinalGame("g1") // …then the games query.

        assertEquals(listOf("Bramwell"), standings.last().map { it.player.name })
        assertEquals(0, standings.last().single().gamesPlayed)
        assertEquals(listOf("Bramwell"), rosters.last().map { it.stored.name })
        assertEquals(0, histories.last()!!.points.size)
        jobs.forEach { it.cancel() }
    }

    @Test
    fun ratingChange_waitsForAPairThatFits() = runTest(UnconfinedTestDispatcher()) {
        // g2 names Zephyra, who isn't in the player list yet: the two don't fit.
        val g2 = finalGame("g2", listOf("Ottoline"), listOf("Zephyra"), Outcome.DRAW, playedAt = 2)
        val games = InMemoryGameRepository(listOf(game, g2))
        val players = InMemoryPlayerRepository(listOf(player("Ottoline"), player("Bramwell")))
        val ratings = RatingsRepository(players, games, dispatcher = UnconfinedTestDispatcher(testScheduler))

        val change = async { ratings.ratingChange("g1") }
        assertFalse("Waits rather than replaying a pair that doesn't fit", change.isCompleted)

        games.deleteFinalGame("g2") // the games catch up
        assertEquals(setOf("Ottoline", "Bramwell"), change.await().keys)
    }

    @Test
    fun keepWatching_carriesOnAfterAFailureAndCountsTheRunOfFailures() = runTest {
        var reads = 0
        val source = flow {
            reads++
            if (reads in 2..3) error("Read failed") // fails twice in a row, after one good read
            emit(reads)
        }
        val failures = mutableListOf<Long>()
        val seen = source
            .onEach { if (it == 1) error("Read failed") } // the first good value fails downstream of the source…
            .keepWatching { _, tries -> failures += tries }
            .take(1)
            .toList()
        // …so: read 1 fails (try 0), reads 2 and 3 fail (tries 1, 2), read 4 arrives.
        assertEquals(listOf(4), seen)
        assertEquals(listOf(0L, 1L, 2L), failures)
    }

    @Test
    fun keepWatching_aGoodValueResetsTheCount() = runTest {
        var reads = 0
        val source = flow {
            reads++
            emit(reads)
            if (reads < 3) error("Read failed") // each read gives one value, then fails
        }
        val failures = mutableListOf<Long>()
        val seen = source.keepWatching { _, tries -> failures += tries }.take(3).toList()
        assertEquals(listOf(1, 2, 3), seen)
        assertEquals("Each failure follows a good value, so each is the first of its run", listOf(0L, 0L), failures)
    }

    @Test
    fun keepWatching_passesValuesThroughUntouched() = runTest {
        assertEquals(7, flow { emit(7) }.keepWatching { _, _ -> error("not called") }.first())
    }
}
