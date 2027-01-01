package io.github.valnrys.teambayes.data

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.valnrys.teambayes.data.db.TeamBayesDatabase
import io.github.valnrys.teambayes.engine.Outcome
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackupRepositoryTest : DatabaseTest() {

    /** A second, empty database: the phone a backup is restored onto. */
    private fun otherPhone(): TeamBayesDatabase =
        Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TeamBayesDatabase::class.java)
            .setDriver(BundledSQLiteDriver())
            .build()

    /**
     * Fills the database the way the app does: players ranked on first run, one added
     * later and deactivated, games finished, one edited, one deleted, and a game left
     * pending (which a backup never holds).
     */
    private suspend fun playSomeGames() {
        players.addPlayersInOrder(listOf("Ottoline", "Bramwell", "Zephyra", "Perpetua"))
        val late = players.addPlayer("Augustina", 21.5)
        val ids = players.players.first().associate { it.name to it.id }
        val (o, b, z, p) = listOf("Ottoline", "Bramwell", "Zephyra", "Perpetua").map(ids::getValue)

        suspend fun finish(playedAt: Long, teamA: List<String>, teamB: List<String>, winner: Outcome, score: Score): String {
            games.savePending(playedAt, teamA, teamB, Selection.GENERATED)
            games.setGoals(teamA.first(), score.a)
            return games.finalise(winner, score.a, score.b)
        }
        val first = finish(100, listOf(o, b), listOf(z, p), Outcome.A_WINS, Score(2, 1))
        finish(200, listOf(o, z), listOf(b, p, late), Outcome.DRAW, Score(1, 1))
        val third = finish(200, listOf(p), listOf(o), Outcome.B_WINS, Score(0, 3))
        games.updateFinalGame(
            games.getFinalGame(first)!!.toEdit().copy(
                teamA = listOf(PlayerGoals(o, 3), PlayerGoals(z, 0)),
                teamB = listOf(PlayerGoals(b, 0), PlayerGoals(p, 0)),
                score = Score(3, 0),
            ),
        )
        games.deleteFinalGame(third)
        players.setActive(late, false)
        games.savePending(300, listOf(o), listOf(b), Selection.MANUAL)
    }

    /** A snapshot unlike anything the app writes itself: imported, unscored, odd times. */
    private val imported = Snapshot(
        players = listOf(
            StoredPlayer("p-ottoline", "Ottoline", active = true, startingMu = 33.333333333333336, createdAt = 1_763_406_161_007),
            StoredPlayer("p-bramwell", "Bramwell", active = true, startingMu = 25.0, createdAt = 1_763_406_161_007),
            StoredPlayer("p-perpetua", "Perpetua", active = false, startingMu = 16.666666666666668, createdAt = 1_763_406_161_008),
        ),
        games = listOf(
            FinalGame(
                id = "g-0001", playedAt = 1_747_220_400_000, createdAt = 1_753_193_004_665,
                selection = Selection.UNKNOWN, source = GameSource.IMPORT, outcome = Outcome.A_WINS, score = null,
                teamA = listOf(PlayerGoals("p-ottoline", 0), PlayerGoals("p-perpetua", 0)),
                teamB = listOf(PlayerGoals("p-bramwell", 0)),
            ),
            FinalGame(
                id = "g-0002", playedAt = 1_765_281_600_000, createdAt = 1_765_316_412_301,
                selection = Selection.GENERATED, source = GameSource.APP, outcome = Outcome.DRAW, score = Score(3, 3),
                teamA = listOf(PlayerGoals("p-bramwell", 3)),
                teamB = listOf(PlayerGoals("p-ottoline", 3)),
            ),
            FinalGame(
                // Same day and entry time as g-0002: the id breaks the tie.
                id = "g-0003", playedAt = 1_765_281_600_000, createdAt = 1_765_316_412_301,
                selection = Selection.EDITED, source = GameSource.IMPORT, outcome = Outcome.B_WINS, score = Score(1, 0),
                teamA = listOf(PlayerGoals("p-bramwell", 1)),
                teamB = listOf(PlayerGoals("p-ottoline", 0), PlayerGoals("p-perpetua", 0)),
            ),
        ),
    )

    private fun Snapshot.sorted() = copy(players = players.sortedBy { it.id })

    @Test
    fun aSnapshotHoldsEveryPlayerAndFinalGameButNotThePendingGame() = runTest {
        playSomeGames()
        val snapshot = backup.snapshot()
        assertEquals(players.players.first().sortedBy { it.id }, snapshot.players.sortedBy { it.id })
        assertEquals(games.finalGames.first(), snapshot.games)
        assertEquals(2, snapshot.games.size)
        assertTrue(snapshot.players.any { !it.active })
        assertFalse(games.pendingGame.first()!!.id in snapshot.games.map { it.id })
    }

    @Test
    fun aRestoredSnapshotGivesIdenticalPlayersGamesAndRatings() = runTest {
        playSomeGames()
        val snapshot = backup.snapshot()

        val phone = otherPhone()
        try {
            val restoredPlayers = RoomPlayerRepository(phone)
            val restoredGames = RoomGameRepository(phone)
            val restoredRatings = RatingsRepository(restoredPlayers, restoredGames)
            RoomBackupRepository(phone).replaceAll(snapshot)

            assertEquals(snapshot.sorted(), RoomBackupRepository(phone).snapshot().sorted())
            assertEquals(players.players.first(), restoredPlayers.players.first())
            assertEquals(games.finalGames.first(), restoredGames.finalGames.first())
            assertEquals(ratings.roster.first(), restoredRatings.roster.first())
            assertEquals(ratings.standings.first(), restoredRatings.standings.first())
            assertNull(restoredGames.pendingGame.first())
        } finally {
            phone.close()
        }
    }

    @Test
    fun idsExactTimesMissingScoresAndSourcesSurvive() = runTest {
        backup.replaceAll(imported)
        assertEquals(imported.sorted(), backup.snapshot().sorted())
        // Replay order is played time, entry time, then id, as the file's order says.
        assertEquals(listOf("g-0001", "g-0002", "g-0003"), games.finalGames.first().map { it.id })
        // Restored games are ordinary final games: they can be edited, and the score rule holds.
        games.updateFinalGame(games.getFinalGame("g-0001")!!.toEdit().copy(outcome = Outcome.DRAW))
        assertNull(games.getFinalGame("g-0001")!!.score)
    }

    @Test
    fun restoringReplacesEverythingAndIsRepeatable() = runTest {
        playSomeGames()
        games.discardPending()
        backup.replaceAll(imported)
        backup.replaceAll(imported) // the same file twice: ids already present must not clash
        assertEquals(imported.sorted(), backup.snapshot().sorted())
        assertEquals(imported.players.map { it.id }.toSet(), players.players.first().map { it.id }.toSet())
    }

    @Test
    fun anEmptySnapshotEmptiesThePhone() = runTest {
        playSomeGames()
        games.discardPending()
        backup.replaceAll(Snapshot(emptyList(), emptyList()))
        assertEquals(Snapshot(emptyList(), emptyList()), backup.snapshot())
    }

    @Test
    fun aPendingGameBlocksRestoreAndNothingChanges() = runTest {
        playSomeGames()
        val before = backup.snapshot()
        val pending = games.pendingGame.first()
        assertThrows(PendingGameBlocksRestoreException::class.java) {
            runBlocking { backup.replaceAll(imported) }
        }
        assertEquals(before, backup.snapshot())
        assertEquals(pending, games.pendingGame.first())
    }

    @Test
    fun aFailurePartWayLeavesTheOldDataUntouched() = runTest {
        playSomeGames()
        games.discardPending()
        val before = backup.snapshot()
        val last = imported.games.last()
        val broken = listOf(
            // The last step (appearances) fails: a game names a player not in the snapshot.
            imported.copy(games = imported.games.dropLast(1) + last.copy(teamB = last.teamB + PlayerGoals("p-ghost", 0))),
            // The games step fails: two games share an id.
            imported.copy(games = imported.games + imported.games.first()),
            // The players step fails: two names the same but for case.
            imported.copy(players = imported.players + imported.players.first().copy(id = "p-other", name = "OTTOLINE")),
            // A player twice in one game.
            imported.copy(games = imported.games.dropLast(1) + last.copy(teamA = last.teamA + last.teamB.first())),
        )
        for (snapshot in broken) {
            val error = runCatching { backup.replaceAll(snapshot) }.exceptionOrNull()
            assertTrue("expected the database to refuse, got $error", error != null && error !is PendingGameBlocksRestoreException)
            assertEquals(before, backup.snapshot())
        }
    }

    /**
     * Rankings watches players and games as two queries; after a restore commits, each
     * re-runs on its own. Every value shown must be one that fits together (all old, or all
     * new), the flow must never fail, and it must end on the restored data.
     */
    @Test
    fun standingsStayHealthyAcrossARestore() = runBlocking {
        playSomeGames()
        games.discardPending()
        val oldIds = players.players.first().map { it.id }.toSet()
        val newIds = imported.players.map { it.id }.toSet()

        val seen = Collections.synchronizedList(mutableListOf<List<PlayerStanding>>())
        var failure: Throwable? = null
        val watcher = launch(Dispatchers.Default) {
            try {
                ratings.standings.collect { seen += it }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                failure = e
            }
        }
        suspend fun waitFor(ids: Set<String>) = withTimeout(5_000) {
            while (seen.lastOrNull()?.map { it.player.id }?.toSet() != ids) delay(10)
        }

        waitFor(oldIds)
        backup.replaceAll(imported)
        waitFor(newIds)
        delay(200) // let any straggling emission arrive
        watcher.cancelAndJoin()

        assertNull(failure)
        val emitted = synchronized(seen) { seen.toList() }
        emitted.forEach { standings ->
            val ids = standings.map { it.player.id }.toSet()
            assertTrue("a mixed value was shown: $ids", ids == oldIds || ids == newIds)
        }
        assertEquals(standingsOf(players.players.first(), games.finalGames.first()), emitted.last())
    }
}
