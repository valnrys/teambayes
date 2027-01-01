package io.github.valnrys.teambayes.data

import io.github.valnrys.teambayes.data.FormResult.DRAW
import io.github.valnrys.teambayes.data.FormResult.LOSS
import io.github.valnrys.teambayes.data.FormResult.WIN
import io.github.valnrys.teambayes.engine.EngineConfig
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.engine.Rating
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StandingsTest {

    private val players = listOf(player("a", 30.0), player("b", 25.0), player("c", 20.0), player("d", 25.0))

    /** A final game with [goals] for the scorers, by player id; everyone else on 0. */
    private fun game(
        id: String,
        teamA: List<String>,
        teamB: List<String>,
        outcome: Outcome,
        playedAt: Long,
        goals: Map<String, Int> = emptyMap(),
    ) = finalGame(id, teamA, teamB, outcome, playedAt = playedAt).copy(
        teamA = teamA.map { PlayerGoals(it, goals[it] ?: 0) },
        teamB = teamB.map { PlayerGoals(it, goals[it] ?: 0) },
    )

    private val g1 = game("g1", listOf("a", "b"), listOf("c", "d"), Outcome.A_WINS, 100, mapOf("a" to 2, "c" to 1))
    private val g2 = game("g2", listOf("a", "c"), listOf("b", "d"), Outcome.DRAW, 200, mapOf("b" to 1, "c" to 1))
    private val g3 = game("g3", listOf("a", "d"), listOf("b", "c"), Outcome.B_WINS, 300, mapOf("c" to 3))

    private fun List<PlayerStanding>.of(id: String) = single { it.player.id == id }

    @Test
    fun `wins draws losses goals and games come from every final game`() {
        val standings = standingsOf(players, listOf(g1, g2, g3))
        val a = standings.of("a")
        assertEquals(listOf(3, 1, 1, 1, 2), listOf(a.gamesPlayed, a.wins, a.draws, a.losses, a.goals))
        val c = standings.of("c")
        assertEquals(listOf(3, 1, 1, 1, 5), listOf(c.gamesPlayed, c.wins, c.draws, c.losses, c.goals))
    }

    @Test
    fun `form is in replay order, oldest first, whatever order the games arrive in`() {
        val standings = standingsOf(players, listOf(g3, g1, g2))
        assertEquals(listOf(WIN, DRAW, LOSS), standings.of("a").form)
        assertEquals(listOf(LOSS, DRAW, WIN), standings.of("c").form)
    }

    @Test
    fun `form keeps only the last five results`() {
        val games = (1..7).map { i ->
            game("g$i", listOf("a"), listOf("b"), if (i <= 2) Outcome.B_WINS else Outcome.A_WINS, i * 100L)
        }
        val a = standingsOf(players, games).of("a")
        assertEquals(7, a.gamesPlayed)
        assertEquals(List(5) { WIN }, a.form)
        assertEquals(List(5) { LOSS }, standingsOf(players, games).of("b").form) // Their two wins were earlier.
    }

    @Test
    fun `same-day games are ordered by entry time, as replay orders them`() {
        val early = game("z", listOf("a"), listOf("b"), Outcome.A_WINS, 100).copy(createdAt = 1)
        val late = game("y", listOf("a"), listOf("b"), Outcome.B_WINS, 100).copy(createdAt = 2)
        assertEquals(listOf(WIN, LOSS), standingsOf(players, listOf(late, early)).of("a").form)
    }

    @Test
    fun `provisional until three games, as in the original web version`() {
        assertTrue(standingsOf(players, listOf(g1, g2)).of("a").provisional)
        assertEquals(1, standingsOf(players, listOf(g1, g2)).of("a").gamesToRank)
        val ranked = standingsOf(players, listOf(g1, g2, g3)).of("a")
        assertFalse(ranked.provisional)
        assertEquals(0, ranked.gamesToRank)
    }

    @Test
    fun `players with no games are included with their starting rating`() {
        val newcomer = player("e", 27.0)
        val e = standingsOf(players + newcomer, listOf(g1)).of("e")
        assertEquals(0, e.gamesPlayed)
        assertTrue(e.form.isEmpty())
        assertEquals(Rating(27.0, EngineConfig.SIGMA0), e.rating)
        assertEquals(GAMES_TO_RANK, e.gamesToRank)
    }

    @Test
    fun `inactive players are included`() {
        val retired = players.map { if (it.id == "b") it.copy(active = false) else it }
        assertFalse(standingsOf(retired, listOf(g1)).of("b").player.active)
    }

    @Test
    fun `ratings and skill match the current ratings replay`() {
        val games = listOf(g1, g2, g3)
        val current = currentRatings(players, games)
        standingsOf(players, games).forEach {
            assertEquals(current.getValue(it.player.id), it.rating)
            assertEquals(skillOf(it.rating), it.skill)
        }
    }

    @Test
    fun `highest skill first, ties by name ignoring case`() {
        val tied = listOf(player("x").copy(name = "bramwell"), player("y").copy(name = "Aurelio"))
        assertEquals(listOf("Aurelio", "bramwell"), standingsOf(tied, emptyList()).map { it.player.name })

        val standings = standingsOf(players, listOf(g1, g2, g3))
        assertEquals(standings.map { it.skill }.sortedDescending(), standings.map { it.skill })
    }

    @Test
    fun `rating history has one point per game, ending at the current rating`() {
        val games = listOf(g3, g1, g2)
        val history = ratingHistoryOf(players, games, "b")!!
        assertEquals(Rating(25.0, EngineConfig.SIGMA0), history.starting)
        assertEquals(listOf("g1", "g2", "g3"), history.points.map { it.gameId })
        assertEquals(listOf(100L, 200L, 300L), history.points.map { it.playedAt })
        assertEquals(currentRatings(players, games).getValue("b"), history.points.last().rating)
        assertEquals(skillOf(history.points.first().rating), history.points.first().skill)
    }

    @Test
    fun `rating history is empty for a player with no games and null for an unknown one`() {
        assertTrue(ratingHistoryOf(players + player("e"), listOf(g1), "e")!!.points.isEmpty())
        assertNull(ratingHistoryOf(players, listOf(g1), "nobody"))
    }
}
