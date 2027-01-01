package io.github.valnrys.teambayes.history

import io.github.valnrys.teambayes.data.FinalGame
import io.github.valnrys.teambayes.data.GameSource
import io.github.valnrys.teambayes.data.PlayerGoals
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.data.Snapshot
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.data.Team
import io.github.valnrys.teambayes.data.backup.BackupCodec
import io.github.valnrys.teambayes.data.backup.ExportResult
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.matchday.toPlayedAt
import io.github.valnrys.teambayes.matchday.winnerFromScores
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
        source = GameSource.APP,
        outcome = outcome,
        score = Score(scoreA, scoreB),
        teamA = listOf(PlayerGoals("ottoline", goals["ottoline"] ?: 0), PlayerGoals("bramwell", goals["bramwell"] ?: 0)),
        teamB = listOf(PlayerGoals("zephyra", goals["zephyra"] ?: 0)),
    )

    @Test
    fun `a game whose score is its goal tally opens with Adjust score off`() {
        val opened = stored(2, 1, Outcome.A_WINS, mapOf("ottoline" to 2, "zephyra" to 1)).toDraft(zone)
        assertEquals(draft.copy(goals = draft.goals + ("bramwell" to 0), playedAt = opened.playedAt), opened)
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
        assertEquals(Score(2, 1), edit.score)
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

    // ---- a stored moment that isn't local noon ----

    private val earlyMorning = LocalDate.of(2026, 11, 14).toPlayedAt(zone) - 5 * 3_600_000L

    @Test
    fun `an edit that keeps the day keeps the stored moment, even if it wasn't noon`() {
        val opened = stored(2, 1, Outcome.A_WINS, mapOf("ottoline" to 2, "zephyra" to 1))
            .copy(playedAt = earlyMorning).toDraft(zone)
        assertEquals(earlyMorning, opened.withGoalChange("bramwell", +1).toEdit(zone).playedAt)
    }

    @Test
    fun `changing the day stores local noon of the new day`() {
        val opened = stored(2, 1, Outcome.A_WINS, mapOf("ottoline" to 2, "zephyra" to 1))
            .copy(playedAt = earlyMorning).toDraft(zone)
        val newDay = LocalDate.of(2026, 11, 10)
        assertEquals(newDay.toPlayedAt(zone), opened.withDate(newDay).toEdit(zone).playedAt)
    }

    // ---- a stored winner that disagrees with the stored score (keptWinner) ----

    private val noScore = stored(0, 0, Outcome.A_WINS, emptyMap()).toDraft(zone)

    @Test
    fun `a game whose winner disagrees with its score keeps the winner through unrelated edits`() {
        assertEquals(Outcome.A_WINS, noScore.result.winner)
        assertEquals(Outcome.A_WINS, noScore.moved("bramwell").toEdit(zone).outcome)
        assertEquals(Outcome.A_WINS, noScore.withDate(LocalDate.of(2026, 11, 10)).toEdit(zone).outcome)
        assertEquals(Outcome.A_WINS, noScore.added("kazimir", Team.B).toEdit(zone).outcome)
    }

    @Test
    fun `changing a goal or a score re-derives the winner`() {
        // The stored 0 – 0 is typed in (adjusted), so a goal change drops the kept winner and the score says draw.
        assertEquals(Outcome.DRAW, noScore.withGoalChange("zephyra", +1).result.winner)
        assertEquals(Outcome.DRAW, noScore.withTypedScore(Team.A, "1").withTypedScore(Team.B, "1").result.winner)
        assertEquals(Outcome.DRAW, noScore.adjustToggled().result.winner)
    }

    @Test
    fun `moving a scorer changes the score, so the kept winner goes`() {
        val scored = stored(2, 1, Outcome.B_WINS, mapOf("ottoline" to 2, "zephyra" to 1)).toDraft(zone)
        assertEquals(Outcome.B_WINS, scored.result.winner)
        assertEquals(Outcome.B_WINS, scored.withDate(today).result.winner)
        assertEquals(Outcome.B_WINS, scored.moved("ottoline").result.winner) // 0 – 3 follows the score
        assertEquals(Outcome.A_WINS, scored.withGoalChange("ottoline", +1).result.winner)
    }

    @Test
    fun `an agreeing game keeps nothing`() {
        assertNull(draft.keptWinner)
        assertNull(noScore.withGoalChange("ottoline", +1).keptWinner)
    }

    @Test
    fun `the kept winner and stored moment survive the saved-state round trip`() {
        val handle = androidx.lifecycle.SavedStateHandle()
        val opened = noScore.copy(playedAt = earlyMorning)
        SavedEdit.writeTo(handle, opened)
        assertEquals(opened, SavedEdit.readFrom(handle))
    }

    // ---- a game whose score was never recorded (unrecordedWinner) ----

    /** Imported: Ottoline and Bramwell beat Zephyra, no score, one known scorer on the losing side. */
    private val unscored = stored(0, 0, Outcome.A_WINS, mapOf("zephyra" to 1)).copy(score = null, source = GameSource.IMPORT)
    private val opened = unscored.toDraft(zone)

    @Test
    fun `a game with no score opens with its winner and no score`() {
        assertEquals(Outcome.A_WINS, opened.unrecordedWinner)
        assertFalse(opened.scoreRecorded)
        assertFalse(opened.adjusted)
        assertNull(opened.keptWinner)
        assertEquals(Outcome.A_WINS, opened.result.winner) // even though the only goal is the Non-bibs'
        assertNull(opened.problem(today))
    }

    @Test
    fun `saving an unscored game unchanged writes no score and the same winner`() {
        val edit = opened.toEdit(zone)
        assertNull(edit.score)
        assertEquals(Outcome.A_WINS, edit.outcome)
        assertEquals(listOf(PlayerGoals("zephyra", 1)), edit.teamB)
    }

    @Test
    fun `adding a goal to either side keeps the stored winner`() {
        val more = opened.withGoalChange("zephyra", +1).withGoalChange("zephyra", +1).withGoalChange("ottoline", +1)
        assertEquals(Outcome.A_WINS, more.result.winner)
        assertEquals(Outcome.A_WINS, more.toEdit(zone).outcome)
        assertNull(more.toEdit(zone).score)
        assertEquals(1, more.toEdit(zone).teamA.first { it.playerId == "ottoline" }.goals)
    }

    @Test
    fun `moving, removing and adding players keeps the stored winner`() {
        assertEquals(Outcome.A_WINS, opened.moved("zephyra").removed("bramwell").added("kazimir", Team.B).result.winner)
    }

    @Test
    fun `no goals at all is fine when the score isn't recorded`() {
        assertNull(opened.withGoalChange("zephyra", -1).problem(today))
        assertEquals(EditProblem.NO_BIBS, opened.removed("ottoline").removed("bramwell").problem(today))
    }

    @Test
    fun `the winner can be chosen, and that alone is a change`() {
        val draw = opened.withUnrecordedWinner(Outcome.DRAW)
        assertEquals(Outcome.DRAW, draw.result.winner)
        assertEquals(Outcome.DRAW, draw.toEdit(zone).outcome)
        assertNull(draw.toEdit(zone).score)
        assertFalse(draw.sameAs(opened))
        assertTrue(draw.withUnrecordedWinner(Outcome.A_WINS).sameAs(opened))
        assertSame(opened, opened.withUnrecordedWinner(Outcome.A_WINS))
    }

    @Test
    fun `a game with a score has no winner choice`() {
        assertSame(draft, draft.withUnrecordedWinner(Outcome.B_WINS))
        assertSame(draft, draft.scoreAdded())
    }

    @Test
    fun `Adjust score and typing do nothing while the score isn't recorded`() {
        assertSame(opened, opened.adjustToggled())
        assertSame(opened, opened.withTypedScore(Team.A, "3"))
    }

    @Test
    fun `adding the final score starts from the tally and the winner then follows the score`() {
        val scored = opened.withGoalChange("ottoline", +1).withGoalChange("ottoline", +1).scoreAdded()
        assertTrue(scored.scoreRecorded)
        assertTrue(scored.adjusted)
        assertEquals("2" to "1", scored.typedA to scored.typedB)
        assertEquals(Outcome.A_WINS, scored.result.winner)
        val edit = scored.toEdit(zone)
        assertEquals(Score(2, 1), edit.score)
        assertEquals(Outcome.A_WINS, edit.outcome)
        // From here on it's an ordinary game.
        assertEquals(Outcome.B_WINS, scored.withTypedScore(Team.A, "0").result.winner)
        assertSame(scored, scored.scoreAdded())
    }

    @Test
    fun `adding the final score to a game whose tally disagrees with the old winner follows the score`() {
        // The only known goal is the Non-bibs': the tally says they won, and now that's what counts.
        val scored = opened.scoreAdded()
        assertEquals(Outcome.B_WINS, scored.result.winner)
        assertEquals(Score(0, 1), scored.toEdit(zone).score)
        assertFalse(scored.sameAs(opened))
    }

    @Test
    fun `undoing the added score goes back to not recorded with the winner on screen`() {
        val back = opened.scoreAdded().withTypedScore(Team.A, "4").scoreRemoved()
        assertFalse(back.scoreRecorded)
        assertEquals(Outcome.A_WINS, back.unrecordedWinner) // 4 – 1 said Bibs
        assertFalse(back.adjusted)
        assertNull(back.toEdit(zone).score)
        assertTrue(opened.scoreAdded().scoreRemoved().withUnrecordedWinner(Outcome.A_WINS).sameAs(opened))
    }

    @Test
    fun `undo is offered only for a game stored without a score`() {
        assertTrue(EditSession(opened.scoreAdded(), original = opened).canRemoveScore)
        assertFalse(EditSession(opened, original = opened).canRemoveScore)
        assertFalse(EditSession(draft.adjustToggled(), original = draft).canRemoveScore)
        assertFalse(EditSession(opened.scoreAdded(), original = null).canRemoveScore)
    }

    @Test
    fun `the unrecorded winner survives the saved-state round trip`() {
        val handle = androidx.lifecycle.SavedStateHandle()
        val edited = opened.withUnrecordedWinner(Outcome.DRAW).withGoalChange("ottoline", +1)
        SavedEdit.writeTo(handle, edited)
        assertEquals(edited, SavedEdit.readFrom(handle))
        val scored = edited.scoreAdded()
        SavedEdit.writeTo(handle, scored)
        assertEquals(scored, SavedEdit.readFrom(handle))
        assertNull(SavedEdit.readFrom(handle)!!.unrecordedWinner)
    }

    @Test
    fun `a saved-state bundle from before this field reads as a game with a score`() {
        val handle = androidx.lifecycle.SavedStateHandle()
        SavedEdit.writeTo(handle, draft)
        handle.remove<String>("history.unrecordedWinner")
        assertEquals(draft, SavedEdit.readFrom(handle))
    }

    // ---- no edit can store a score that contradicts its winner ----

    @Test
    fun `from any game the app or a file can hold, no sequence of edits saves a score that contradicts the winner`() {
        // A backup file and Match day only ever give a game whose winner follows its score, or
        // no score and any winner. The reader refuses anything else, and the app's own export
        // reads its file back, so a contradiction saved here would stop the phone backing up.
        //
        // keptWinner can't come into play: toDraft sets it only when the stored winner differs
        // from the stored score's, which no game here has, and every other change either keeps
        // it as it is or clears it. So a scored draft's winner is worked out from its score.
        val people = listOf("ottoline", "bramwell", "zephyra", "perpetua", "kazimir")
        val everyone = people.map { StoredPlayer(it, it.replaceFirstChar(Char::uppercase), active = true, startingMu = 25.0, createdAt = 1) }
        val exportedAt = java.time.Instant.parse("2027-01-01T12:00:00Z")
        val tried = mutableSetOf<String>()
        var saves = 0
        // What can be typed in a score box: blank (which counts as 0), the ends of the range,
        // too many digits, and things that aren't digits at all.
        val typings: List<(kotlin.random.Random) -> String> = listOf(
            { "" }, { "0" }, { "99" }, { "100" }, { "7a" }, { "-3" }, { " " }, { "\u0663" },
            { it.nextInt(0, 100).toString() }, { it.nextInt(0, 6).toString() },
        )
        repeat(3000) { seed ->
            val random = kotlin.random.Random(seed)
            val split = random.nextInt(1, people.size)
            val goals = people.associateWith { if (random.nextInt(3) == 0) random.nextInt(0, 4) else 0 }
            val teamA = people.take(split)
            val teamB = people.drop(split)
            // Mostly small scores, sometimes anything up to 99.
            fun side() = if (random.nextInt(4) == 0) random.nextInt(0, 100) else random.nextInt(0, 6)
            val score = if (random.nextBoolean()) null else Score(side(), side())
            val game = FinalGame(
                id = "g1",
                playedAt = LocalDate.of(2026, 11, 14).toPlayedAt(zone),
                createdAt = 5,
                selection = Selection.UNKNOWN,
                source = GameSource.IMPORT,
                outcome = score?.let { winnerFromScores(it.a, it.b) } ?: Outcome.entries.random(random),
                score = score,
                teamA = teamA.map { PlayerGoals(it, goals.getValue(it)) },
                teamB = teamB.map { PlayerGoals(it, goals.getValue(it)) },
            )
            var d = game.toDraft(zone)
            repeat(random.nextInt(0, 12)) {
                val who = people.random(random)
                val (kind, next) = when (random.nextInt(9)) {
                    0 -> "goal" to d.withGoalChange(who, if (random.nextBoolean()) 1 else -1)
                    1 -> "adjust" to d.adjustToggled()
                    2 -> "typed" to d.withTypedScore(Team.entries.random(random), typings.random(random)(random))
                    3 -> "winner" to d.withUnrecordedWinner(Outcome.entries.random(random))
                    4 -> "added" to d.scoreAdded()
                    // The screen offers this only for a game stored with no score.
                    5 -> "removed" to (if (game.score == null) d.scoreRemoved() else d)
                    6 -> "moved" to d.moved(who)
                    7 -> "out" to d.removed(who)
                    else -> "in" to d.added(who, Team.entries.random(random))
                }
                // Counted only when it changed the draft, so "every kind tried" means something.
                if (next != d) tried += kind
                d = next
            }
            // Only a draft with no problem can be saved (an empty side, or an untouched 0-0).
            if (d.problem(today) != null) return@repeat
            val edit = d.toEdit(zone)
            // Saved, then backed up: export reads its own file back with the reader's rules,
            // so this checks the very rule a restore would apply, not the app's own helper.
            val saved = game.copy(playedAt = edit.playedAt, teamA = edit.teamA, teamB = edit.teamB, score = edit.score, outcome = edit.outcome)
            val result = BackupCodec.export(Snapshot(everyone, listOf(saved)), exportedAt, zone, "TeamBayes test")
            if (result !is ExportResult.Ready) throw AssertionError("seed $seed: $d saved as $saved, export says $result")
            saves++
        }
        assertTrue("saves $saves", saves > 1000)
        assertEquals(setOf("goal", "adjust", "typed", "winner", "added", "removed", "moved", "out", "in"), tried)
    }
}
