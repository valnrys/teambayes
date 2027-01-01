package io.github.valnrys.teambayes.data

import io.github.valnrys.teambayes.data.db.AppearanceEntity
import io.github.valnrys.teambayes.data.db.GameEntity
import io.github.valnrys.teambayes.data.db.GameWithAppearances
import io.github.valnrys.teambayes.data.db.PlayerEntity
import io.github.valnrys.teambayes.engine.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class MappingTest {

    private fun row(
        status: String,
        winner: String? = null,
        scoreA: Int? = null,
        scoreB: Int? = null,
        selection: String = "edited",
        source: String = "app",
    ) =
        GameWithAppearances(
            game = GameEntity(
                id = "g1", playedAt = 1_000, status = status,
                pendingSlot = if (status == "pending") 1 else null,
                winner = winner, scoreA = scoreA, scoreB = scoreB,
                selection = selection, createdAt = 2_000, source = source,
            ),
            appearances = listOf(
                AppearanceEntity("g1", "zed", "b", 1),
                AppearanceEntity("g1", "bob", "a", 2),
                AppearanceEntity("g1", "amy", "a", 0),
            ),
        )

    @Test
    fun `winner codes round-trip`() {
        for (outcome in Outcome.entries) assertEquals(outcome, outcomeFromCode(outcome.toCode()))
        assertEquals(listOf("a", "b", "draw"), Outcome.entries.map { it.toCode() })
    }

    @Test
    fun `selection and team codes are lower case`() {
        assertEquals("generated", Selection.GENERATED.toCode())
        assertEquals("manual", Selection.MANUAL.toCode())
        assertEquals(Selection.EDITED, selectionFromCode("edited"))
        assertEquals("a", Team.A.toCode())
    }

    @Test
    fun `unknown codes fail loudly`() {
        assertThrows(IllegalStateException::class.java) { outcomeFromCode("tie") }
        assertThrows(IllegalStateException::class.java) { selectionFromCode("random") }
    }

    @Test
    fun `pending row without a score has no override`() {
        val pending = row("pending").toPendingGame()
        assertNull(pending.scoreOverride)
        assertEquals(Selection.EDITED, pending.selection)
        assertEquals(listOf("amy", "bob"), pending.teamA.map { it.playerId })
        assertEquals(listOf(PlayerGoals("zed", 1)), pending.teamB)
    }

    @Test
    fun `pending row with a score has an override`() {
        assertEquals(Score(3, 2), row("pending", scoreA = 3, scoreB = 2).toPendingGame().scoreOverride)
    }

    @Test
    fun `final row maps to a final game`() {
        val game = row("final", winner = "draw", scoreA = 2, scoreB = 2).toFinalGame()
        assertEquals(Outcome.DRAW, game.outcome)
        assertEquals(Score(2, 2), game.score)
        assertEquals(1_000, game.playedAt)
        assertEquals(2_000, game.createdAt)
        assertEquals(GameSource.APP, game.source)
    }

    @Test
    fun `an imported final game may have no score and an unknown selection`() {
        val game = row("final", winner = "b", selection = "unknown", source = "import").toFinalGame()
        assertNull(game.score)
        assertEquals(Selection.UNKNOWN, game.selection)
        assertEquals(GameSource.IMPORT, game.source)
        assertEquals(Outcome.B_WINS, game.outcome)
        assertEquals(listOf(PlayerGoals("amy", 0), PlayerGoals("bob", 2)), game.teamA)
    }

    @Test
    fun `half a score fails loudly`() {
        assertThrows(IllegalStateException::class.java) { row("final", "a", scoreA = 1).toFinalGame() }
        assertThrows(IllegalStateException::class.java) { row("final", "a", scoreB = 1).toFinalGame() }
    }

    @Test
    fun `unknown and source codes are lower case and round-trip`() {
        assertEquals("unknown", Selection.UNKNOWN.toCode())
        for (selection in Selection.entries) assertEquals(selection, selectionFromCode(selection.toCode()))
        assertEquals(listOf("app", "import"), GameSource.entries.map { it.toCode() })
        for (source in GameSource.entries) assertEquals(source, sourceFromCode(source.toCode()))
        assertThrows(IllegalStateException::class.java) { sourceFromCode("web") }
    }

    @Test
    fun `a final game writes back to the row it was read from`() {
        for (original in listOf(
            row("final", winner = "draw", scoreA = 2, scoreB = 2),
            row("final", winner = "b", selection = "unknown", source = "import"),
        )) {
            val game = original.toFinalGame()
            assertEquals(original.game, game.toEntity())
            assertEquals(original.appearances.sortedBy { it.playerId }, game.toAppearanceEntities().sortedBy { it.playerId })
        }
    }

    @Test
    fun `a new game is entered on the app`() {
        assertEquals("app", newGameRow("g", 1, Selection.MANUAL, createdAt = 2).source)
    }

    @Test
    fun `a player writes back to the row it was read from`() {
        val row = PlayerEntity("p1", "Ottoline", active = false, startingMu = 33.333333333333336, createdAt = 7)
        assertEquals(row, row.toStoredPlayer().toEntity())
    }

    @Test
    fun `a row is only read as the kind it is`() {
        assertThrows(IllegalStateException::class.java) { row("final", "a", 1, 0).toPendingGame() }
        assertThrows(IllegalStateException::class.java) { row("pending").toFinalGame() }
        assertThrows(IllegalStateException::class.java) { row("final", winner = null, scoreA = 1, scoreB = 0).toFinalGame() }
    }
}
