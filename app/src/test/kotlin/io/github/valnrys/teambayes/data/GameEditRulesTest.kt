package io.github.valnrys.teambayes.data

import io.github.valnrys.teambayes.engine.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The checks and the selection rule behind `GameRepository.updateFinalGame`. */
class GameEditRulesTest {

    private val game = finalGame("g", listOf("a", "b"), listOf("c", "d"), Outcome.A_WINS)
    private val unchanged = game.toEdit()

    @Test
    fun `an unchanged edit passes`() {
        validateEdit(unchanged)
    }

    @Test
    fun `an empty team, a repeated player, negative goals or a negative score are refused`() {
        val bad = listOf(
            unchanged.copy(teamB = emptyList()),
            unchanged.copy(teamB = unchanged.teamB + PlayerGoals("a", 0)),
            unchanged.copy(teamA = listOf(PlayerGoals("a", -1), PlayerGoals("b", 0))),
            unchanged.copy(score = Score(0, -1)),
        )
        bad.forEach { edit -> assertThrows(IllegalArgumentException::class.java) { validateEdit(edit) } }
    }

    @Test
    fun `a generated game whose line-ups change becomes edited`() {
        val swapped = unchanged.copy(
            teamA = listOf(PlayerGoals("a", 0), PlayerGoals("c", 0)),
            teamB = listOf(PlayerGoals("b", 0), PlayerGoals("d", 0)),
        )
        assertEquals(Selection.EDITED, selectionAfterEdit(game, swapped))
    }

    @Test
    fun `goals, score, winner and date alone keep the selection`() {
        val corrected = unchanged.copy(
            playedAt = 5,
            score = Score(3, 3),
            outcome = Outcome.DRAW,
            teamA = listOf(PlayerGoals("b", 0), PlayerGoals("a", 3)), // Same players, new order.
        )
        assertEquals(Selection.GENERATED, selectionAfterEdit(game, corrected))
    }

    @Test
    fun `manual, edited and unknown games stay as they are`() {
        val moved = unchanged.copy(teamA = listOf(PlayerGoals("a", 0)), teamB = listOf(PlayerGoals("b", 0)))
        assertEquals(Selection.MANUAL, selectionAfterEdit(game.copy(selection = Selection.MANUAL), moved))
        assertEquals(Selection.EDITED, selectionAfterEdit(game.copy(selection = Selection.EDITED), moved))
        assertEquals(Selection.UNKNOWN, selectionAfterEdit(game.copy(selection = Selection.UNKNOWN), moved))
    }

    @Test
    fun `an edit can keep a missing score missing, or add one`() {
        val imported = game.copy(score = null)
        requireScoreKept(imported, imported.toEdit())
        requireScoreKept(imported, imported.toEdit().copy(score = Score(2, 1)))
        validateEdit(imported.toEdit())
    }

    @Test
    fun `an edit can't take a recorded score away`() {
        assertThrows(IllegalArgumentException::class.java) { requireScoreKept(game, unchanged.copy(score = null)) }
    }
}
