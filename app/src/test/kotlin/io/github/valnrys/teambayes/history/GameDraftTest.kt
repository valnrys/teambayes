package io.github.valnrys.teambayes.history

import io.github.valnrys.teambayes.data.FinalGame
import io.github.valnrys.teambayes.data.PlayerGoals
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.data.Team
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.matchday.toPlayedAt
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The edit rules on their own: no Android, no storage. Invented names only. */
class GameDraftTest {

    private val zone = ZoneId.of("Europe/London")
    private val today = LocalDate.of(2026, 11, 17)

    private val draft = GameDraft(
        gameId = "g1",
        date = LocalDate.of(2026, 11, 14),
        teamA = listOf("ottoline", "bramwell"),
        teamB = listOf("zephyra"),
        goals = mapOf("ottoline" to 2, "zephyra" to 1),
    )

    private fun stored(scoreA: Int, scoreB: Int, outcome: Outcome, goals: Map<String, Int>) = FinalGame(
        id = "g1",
        playedAt = LocalDate.of(2026, 11, 14).toPlayedAt(zone),
        createdAt = 5,
        selection = Selection.GENERATED,
        outcome = outcome,
        scoreA = scoreA,
        scoreB = scoreB,
        teamA = listOf(PlayerGoals("ottoline", goals["ottoline"] ?: 0), PlayerGoals("bramwell", goals["bramwell"] ?: 0)),
        teamB = listOf(PlayerGoals("zephyra", goals["zephyra"] ?: 0)),
    )

    @Test
    fun `a game whose score is its goal tally opens with Adjust score off`() {
        val opened = stored(2, 1, Outcome.A_WINS, mapOf("ottoline" to 2, "zephyra" to 1)).toDraft(zone)
        assertEquals(draft.copy(goals = draft.goals + ("bramwell" to 0)), opened)
    }

    @Test
    fun `a game whose score differs from its goals opens adjusted, so saving keeps the score`() {
        val opened = stored(3, 1, Outcome.A_WINS, mapOf("ottoline" to 2, "zephyra" to 1)).toDraft(zone)
        assertTrue(opened.adjusted)
        assertEquals(3 to 1, opened.result.scoreA to opened.result.scoreB)
    }

    @Test
    fun `a 0-0 game with no goals opens adjusted, so it can still be saved`() {
        val opened = stored(0, 0, Outcome.DRAW, emptyMap()).toDraft(zone)
        assertTrue(opened.adjusted)
        assertNull(opened.problem(today))
    }

    @Test
    fun `the day reads back as the same local day it was stored on`() {
        assertEquals(LocalDate.of(2026, 11, 14), stored(0, 0, Outcome.DRAW, emptyMap()).toDraft(zone).date)
    }

    @Test
    fun `toEdit stores local noon, the tally and a winner that follows it`() {
        val edit = draft.toEdit(zone)
        assertEquals(LocalDate.of(2026, 11, 14).toPlayedAt(zone), edit.playedAt)
        assertEquals(2 to 1, edit.scoreA to edit.scoreB)
        assertEquals(Outcome.A_WINS, edit.outcome)
        assertEquals(listOf(PlayerGoals("ottoline", 2), PlayerGoals("bramwell", 0)), edit.teamA)
    }

    @Test
    fun `the winner follows the score whatever the goals were`() {
        val level = draft.withGoalChange("zephyra", +1)
        assertEquals(Outcome.DRAW, level.result.winner)
        assertEquals(Outcome.B_WINS, level.withGoalChange("zephyra", +1).result.winner)
    }

    @Test
    fun `goals never go below 0 and strangers get none`() {
        assertSame(draft, draft.withGoalChange("bramwell", -1))
        assertSame(draft, draft.withGoalChange("kazimir", +1))
    }

    @Test
    fun `moving a player swaps their side and keeps their goals`() {
        val moved = draft.moved("ottoline")
        assertEquals(listOf("bramwell"), moved.teamA)
        assertEquals(listOf("zephyra", "ottoline"), moved.teamB)
        assertEquals(2, moved.goalsOf("ottoline"))
        assertEquals(0 to 3, moved.result.scoreA to moved.result.scoreB) // his 2 goals now count for the other side
    }

    @Test
    fun `removing a player takes their goals with them`() {
        val removed = draft.removed("ottoline")
        assertEquals(listOf("bramwell"), removed.teamA)
        assertEquals(0, removed.goalsOf("ottoline"))
        assertEquals(0, removed.result.scoreA)
    }

    @Test
    fun `adding puts a player on the chosen side, once`() {
        val added = draft.added("kazimir", Team.B)
        assertEquals(listOf("zephyra", "kazimir"), added.teamB)
        assertSame(added, added.added("kazimir", Team.A))
        assertSame(draft, draft.added("ottoline", Team.B))
    }

    @Test
    fun `an empty side is a problem`() {
        assertEquals(EditProblem.NO_BIBS, draft.removed("ottoline").removed("bramwell").problem(today))
        assertEquals(EditProblem.NO_NON_BIBS, draft.removed("zephyra").problem(today))
    }

    @Test
    fun `a day after today is a problem`() {
        assertEquals(EditProblem.FUTURE_DATE, draft.withDate(today.plusDays(1)).problem(today))
        assertNull(draft.withDate(today).problem(today))
    }

    @Test
    fun `an untouched 0-0 is not a result unless the score is adjusted`() {
        val noGoals = GameDraft("g1", today, listOf("a"), listOf("b"))
        assertEquals(EditProblem.NO_RESULT, noGoals.problem(today))
        assertNull(noGoals.adjustToggled().problem(today))
    }

    @Test
    fun `turning Adjust score on starts from the tally and off goes back to it`() {
        val on = draft.adjustToggled()
        assertTrue(on.adjusted)
        assertEquals("2", on.typedA)
        assertEquals("1", on.typedB)
        val off = on.withTypedScore(Team.A, "7").adjustToggled()
        assertFalse(off.adjusted)
        assertEquals(2, off.result.scoreA)
    }

    @Test
    fun `a typed score replaces the tally and the winner follows it`() {
        val typed = draft.adjustToggled().withTypedScore(Team.A, "1").withTypedScore(Team.B, "4")
        assertEquals(1 to 4, typed.result.scoreA to typed.result.scoreB)
        assertEquals(Outcome.B_WINS, typed.result.winner)
    }

    @Test
    fun `typed scores keep only digits, at most two, and blank reads as 0`() {
        val typed = draft.adjustToggled()
        assertEquals("3", typed.withTypedScore(Team.A, "-3").typedA)
        assertEquals("12", typed.withTypedScore(Team.A, "123").typedA)
        assertEquals("", typed.withTypedScore(Team.A, "abc").typedA)
        assertEquals(0, typed.withTypedScore(Team.A, "").result.scoreA)
    }

    @Test
    fun `typing is ignored while Adjust score is off`() {
        assertSame(draft, draft.withTypedScore(Team.A, "9"))
    }
}
