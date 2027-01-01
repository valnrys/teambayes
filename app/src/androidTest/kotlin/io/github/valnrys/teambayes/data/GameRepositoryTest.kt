package io.github.valnrys.teambayes.data

import androidx.room3.useReaderConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.valnrys.teambayes.engine.Outcome
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GameRepositoryTest : DatabaseTest() {

    /** Adds four players and returns their ids, in the order given. */
    private suspend fun fourPlayers(): List<String> =
        listOf("Amy", "Bob", "Cal", "Dee").map { players.addPlayer(it, 25.0) }

    @Test
    fun savePendingStoresTeamsWithZeroGoals() = runTest {
        val (a, b, c, d) = fourPlayers()
        val id = games.savePending(5_000, listOf(a, b), listOf(c, d), Selection.EDITED)

        val pending = games.pendingGame.first()
        assertNotNull(pending)
        assertEquals(id, pending!!.id)
        assertEquals(5_000, pending.playedAt)
        assertEquals(Selection.EDITED, pending.selection)
        assertEquals(setOf(a, b), pending.teamA.map { it.playerId }.toSet())
        assertEquals(setOf(c, d), pending.teamB.map { it.playerId }.toSet())
        assertTrue((pending.teamA + pending.teamB).all { it.goals == 0 })
        assertNull(pending.scoreOverride)
        assertTrue(games.finalGames.first().isEmpty())
    }

    @Test
    fun onlyOnePendingGameAtATime() = runTest {
        val (a, b, c, d) = fourPlayers()
        games.savePending(1, listOf(a), listOf(b), Selection.MANUAL)

        assertThrows(PendingGameExistsException::class.java) {
            kotlinx.coroutines.runBlocking { games.savePending(2, listOf(c), listOf(d), Selection.MANUAL) }
        }
        assertEquals(1L, games.pendingGame.first()!!.playedAt)
    }

    @Test
    fun theSchemaAlsoRefusesASecondPendingGame() = runTest {
        val (a, b) = fourPlayers()
        games.savePending(1, listOf(a), listOf(b), Selection.MANUAL)
        val second = io.github.valnrys.teambayes.data.db.GameEntity(
            id = "sneaky", playedAt = 2, status = "pending", pendingSlot = 1, winner = null,
            scoreA = null, scoreB = null, selection = "manual", createdAt = 2, source = "app",
        )
        // Skips the repository's check on purpose: the unique index must stop it.
        assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking { db.gameDao().insertGame(second) }
        }
    }

    @Test
    fun invalidTeamsAreRejected() = runTest {
        val (a, b) = fourPlayers()
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking { games.savePending(1, emptyList(), listOf(b), Selection.MANUAL) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking { games.savePending(1, listOf(a), listOf(a), Selection.MANUAL) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking { games.savePending(1, listOf(a), listOf("ghost"), Selection.MANUAL) }
        }
        assertNull(games.pendingGame.first())
    }

    @Test
    fun goalsAndScoreOverrideAreStoredOnThePendingGame() = runTest {
        val (a, b) = fourPlayers()
        games.savePending(1, listOf(a), listOf(b), Selection.GENERATED)

        games.setGoals(a, 3)
        games.setScoreOverride(Score(4, 1))

        val pending = games.pendingGame.first()!!
        assertEquals(3, pending.teamA.single().goals)
        assertEquals(Score(4, 1), pending.scoreOverride)

        games.setScoreOverride(null)
        assertNull(games.pendingGame.first()!!.scoreOverride)
    }

    @Test
    fun badGoalWritesAreRejected() = runTest {
        val (a, b, c) = fourPlayers()
        assertThrows(NoPendingGameException::class.java) {
            kotlinx.coroutines.runBlocking { games.setGoals(a, 1) }
        }
        games.savePending(1, listOf(a), listOf(b), Selection.GENERATED)
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking { games.setGoals(a, -1) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking { games.setGoals(c, 1) } // not in this game
        }
    }

    @Test
    fun finaliseTurnsPendingIntoAFinalGameAndFreesTheSlot() = runTest {
        val (a, b, c, d) = fourPlayers()
        val id = games.savePending(1, listOf(a), listOf(b), Selection.GENERATED)
        games.setGoals(a, 2)

        assertEquals(id, games.finalise(Outcome.A_WINS, 2, 0))

        assertNull(games.pendingGame.first())
        val final = games.finalGames.first().single()
        assertEquals(id, final.id)
        assertEquals(Outcome.A_WINS, final.outcome)
        assertEquals(Score(2, 0), final.score)
        assertEquals(2, final.teamA.single().goals)

        // A new pending game is now allowed.
        games.savePending(2, listOf(c), listOf(d), Selection.MANUAL)
        assertNotNull(games.pendingGame.first())
        assertEquals(1, games.finalGames.first().size)
    }

    @Test
    fun finaliseWithoutAPendingGameFails() = runTest {
        assertThrows(NoPendingGameException::class.java) {
            kotlinx.coroutines.runBlocking { games.finalise(Outcome.DRAW, 0, 0) }
        }
    }

    @Test
    fun discardRemovesThePendingGameAndItsAppearances() = runTest {
        val (a, b) = fourPlayers()
        games.savePending(1, listOf(a), listOf(b), Selection.GENERATED)
        games.setGoals(a, 1)

        games.discardPending()

        assertNull(games.pendingGame.first())
        val leftover = db.useReaderConnection { connection ->
            connection.usePrepared("SELECT COUNT(*) FROM appearances") { statement ->
                statement.step()
                statement.getLong(0)
            }
        }
        assertEquals(0L, leftover) // the cascade took them
        games.discardPending() // harmless when nothing is pending
    }

    @Test
    fun discardLeavesFinalGamesAlone() = runTest {
        val (a, b, c, d) = fourPlayers()
        games.savePending(1, listOf(a), listOf(b), Selection.GENERATED)
        games.finalise(Outcome.DRAW, 0, 0)
        games.savePending(2, listOf(c), listOf(d), Selection.GENERATED)

        games.discardPending()

        val final = games.finalGames.first().single()
        assertEquals(listOf(a), final.teamA.map { it.playerId })
    }

    @Test
    fun deletePendingGameCannotEraseAFinalGame() = runTest {
        val (a, b) = fourPlayers()
        val id = games.savePending(1, listOf(a), listOf(b), Selection.GENERATED)
        games.finalise(Outcome.DRAW, 0, 0)

        db.gameDao().deletePendingGame(id)

        assertEquals(1, games.finalGames.first().size)
    }

    // ---- Reading, editing and deleting a final game (the History screen) -----------------

    /** A final game, a+b v c+d, Bibs won 2-1, picked by the balancer. Returns its id. */
    private suspend fun finalGame(a: String, b: String, c: String, d: String, playedAt: Long = 1): String {
        games.savePending(playedAt, listOf(a, b), listOf(c, d), Selection.GENERATED)
        games.setGoals(a, 2)
        games.setGoals(c, 1)
        return games.finalise(Outcome.A_WINS, 2, 1)
    }

    @Test
    fun getFinalGameReadsOneFinalGameOnly() = runTest {
        val (a, b, c, d) = fourPlayers()
        val id = finalGame(a, b, c, d)
        assertEquals(games.finalGames.first().single(), games.getFinalGame(id))
        val pendingId = games.savePending(2, listOf(a), listOf(b), Selection.MANUAL)
        assertNull(games.getFinalGame(pendingId))
        assertNull(games.getFinalGame("ghost"))
    }

    @Test
    fun updateFinalGameRewritesDateTeamsGoalsScoreAndWinner() = runTest {
        val (a, b, c, d) = fourPlayers()
        val id = finalGame(a, b, c, d)
        val before = games.getFinalGame(id)!!

        games.updateFinalGame(
            FinalGameEdit(
                id = id,
                playedAt = 500,
                teamA = listOf(PlayerGoals(a, 1), PlayerGoals(c, 0)),
                teamB = listOf(PlayerGoals(b, 3), PlayerGoals(d, 0)),
                score = Score(1, 3),
                outcome = Outcome.B_WINS,
            ),
        )

        val after = games.getFinalGame(id)!!
        assertEquals(500L, after.playedAt)
        assertEquals(before.createdAt, after.createdAt) // keeps its place among same-day games
        assertEquals(listOf(PlayerGoals(a, 1), PlayerGoals(c, 0)).sortedBy { it.playerId }, after.teamA)
        assertEquals(listOf(PlayerGoals(b, 3), PlayerGoals(d, 0)).sortedBy { it.playerId }, after.teamB)
        assertEquals(Outcome.B_WINS, after.outcome)
        assertEquals(Score(1, 3), after.score)
        assertEquals(Selection.EDITED, after.selection) // the balancer's split was changed
    }

    @Test
    fun updateFinalGameCanDropAndAddPlayers() = runTest {
        val (a, b, c, d) = fourPlayers()
        val extra = players.addPlayer("Ottoline", 25.0)
        val id = finalGame(a, b, c, d)
        games.updateFinalGame(
            games.getFinalGame(id)!!.toEdit().copy(
                teamA = listOf(PlayerGoals(a, 2), PlayerGoals(extra, 0)),
                teamB = listOf(PlayerGoals(c, 1)),
            ),
        )
        val after = games.getFinalGame(id)!!
        assertEquals(setOf(a, extra, c), (after.teamA + after.teamB).map { it.playerId }.toSet())
        players.deletePlayer(b) // b no longer appears anywhere, so may go
    }

    @Test
    fun updateFinalGameRefusesAPendingOrMissingGame() = runTest {
        val (a, b) = fourPlayers()
        val pendingId = games.savePending(1, listOf(a), listOf(b), Selection.MANUAL)
        val edit = FinalGameEdit(pendingId, 1, listOf(PlayerGoals(a, 0)), listOf(PlayerGoals(b, 0)), Score(0, 0), Outcome.DRAW)
        assertThrows(NoSuchGameException::class.java) {
            kotlinx.coroutines.runBlocking { games.updateFinalGame(edit) }
        }
        assertThrows(NoSuchGameException::class.java) {
            kotlinx.coroutines.runBlocking { games.updateFinalGame(edit.copy(id = "ghost")) }
        }
        assertNotNull(games.pendingGame.first()) // untouched
    }

    @Test
    fun updateFinalGameRefusesBadTeamsAndChangesNothing() = runTest {
        val (a, b, c, d) = fourPlayers()
        val id = finalGame(a, b, c, d)
        val before = games.getFinalGame(id)!!
        val good = before.toEdit()
        listOf(
            good.copy(teamB = emptyList()),
            good.copy(teamB = good.teamB + PlayerGoals(a, 0)),
            good.copy(teamB = good.teamB + PlayerGoals("ghost", 0)),
            good.copy(teamA = listOf(PlayerGoals(a, -1), PlayerGoals(b, 0))),
            good.copy(score = Score(-1, 0)),
            good.copy(score = null), // a recorded score can't be removed
        ).forEach { bad ->
            assertThrows(IllegalArgumentException::class.java) {
                kotlinx.coroutines.runBlocking { games.updateFinalGame(bad) }
            }
        }
        assertEquals(before, games.getFinalGame(id))
    }

    @Test
    fun deleteFinalGameRemovesItAndItsAppearances() = runTest {
        val (a, b, c, d) = fourPlayers()
        val first = finalGame(a, b, c, d, playedAt = 1)
        val second = finalGame(a, b, c, d, playedAt = 2)

        games.deleteFinalGame(first)

        assertEquals(listOf(second), games.finalGames.first().map { it.id })
        val leftover = db.useReaderConnection { connection ->
            connection.usePrepared("SELECT COUNT(*) FROM appearances WHERE game_id = ?") { statement ->
                statement.bindText(1, first)
                statement.step()
                statement.getLong(0)
            }
        }
        assertEquals(0L, leftover)
        assertThrows(NoSuchGameException::class.java) {
            kotlinx.coroutines.runBlocking { games.deleteFinalGame(first) }
        }
    }

    @Test
    fun aFinishedGameHasAScoreAndComesFromTheApp() = runTest {
        val (a, b, c, d) = fourPlayers()
        val id = finalGame(a, b, c, d)
        val game = games.getFinalGame(id)!!
        assertEquals(Score(2, 1), game.score)
        assertEquals(GameSource.APP, game.source)
    }

    /** Stores an imported-style final game with no score, straight through the DAO. */
    private suspend fun unscoredGame(a: String, b: String): String {
        db.gameDao().insertGame(
            io.github.valnrys.teambayes.data.db.GameEntity(
                id = "imported", playedAt = 10, status = "final", pendingSlot = null, winner = "b",
                scoreA = null, scoreB = null, selection = "unknown", createdAt = 11, source = "import",
            ),
        )
        db.gameDao().insertAppearances(
            listOf(
                io.github.valnrys.teambayes.data.db.AppearanceEntity("imported", a, "a", 0),
                io.github.valnrys.teambayes.data.db.AppearanceEntity("imported", b, "b", 1),
            ),
        )
        return "imported"
    }

    @Test
    fun anUnscoredGameCanBeEditedWithoutAScoreAndKeepsItsSource() = runTest {
        val (a, b, c) = fourPlayers()
        val id = unscoredGame(a, b)
        val before = games.getFinalGame(id)!!
        assertNull(before.score)

        games.updateFinalGame(before.toEdit().copy(teamA = before.teamA + PlayerGoals(c, 0)))

        val after = games.getFinalGame(id)!!
        assertNull(after.score)
        assertEquals(Outcome.B_WINS, after.outcome)
        assertEquals(Selection.UNKNOWN, after.selection) // not claimed as the balancer's, or anyone's
        assertEquals(GameSource.IMPORT, after.source)
        assertEquals(setOf(a, c), after.teamA.map { it.playerId }.toSet())
    }

    @Test
    fun anUnscoredGameCanBeGivenAScore() = runTest {
        val (a, b) = fourPlayers()
        val id = unscoredGame(a, b)
        games.updateFinalGame(games.getFinalGame(id)!!.toEdit().copy(score = Score(0, 1)))
        assertEquals(Score(0, 1), games.getFinalGame(id)!!.score)
    }

    @Test
    fun aRecordedScoreCantBeRemoved() = runTest {
        val (a, b, c, d) = fourPlayers()
        val id = finalGame(a, b, c, d)
        val before = games.getFinalGame(id)!!
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking { games.updateFinalGame(before.toEdit().copy(score = null)) }
        }
        assertEquals(before, games.getFinalGame(id))
    }

    @Test
    fun deleteFinalGameCannotEraseThePendingGame() = runTest {
        val (a, b) = fourPlayers()
        val id = games.savePending(1, listOf(a), listOf(b), Selection.MANUAL)
        assertThrows(NoSuchGameException::class.java) {
            kotlinx.coroutines.runBlocking { games.deleteFinalGame(id) }
        }
        assertEquals(id, games.pendingGame.first()?.id)
    }
}
