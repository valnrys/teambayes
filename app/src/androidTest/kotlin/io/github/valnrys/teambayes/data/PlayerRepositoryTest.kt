package io.github.valnrys.teambayes.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.valnrys.teambayes.engine.EngineConfig
import io.github.valnrys.teambayes.engine.Prior
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerRepositoryTest : DatabaseTest() {

    @Test
    fun firstRunStoresPlayersWithPriorMus() = runTest {
        players.addPlayersInOrder(listOf("Zoe", "Bob", "Amy"))

        val stored = players.players.first()
        assertEquals(listOf("Amy", "Bob", "Zoe"), stored.map { it.name }) // alphabetical
        val mus = Prior.fromRankOrder(3)
        assertEquals(mus[0], stored.first { it.name == "Zoe" }.startingMu, 1e-12)
        assertEquals(mus[2], stored.first { it.name == "Amy" }.startingMu, 1e-12)
        assertTrue(stored.all { it.active })
    }

    @Test
    fun namesAreUniqueIgnoringCase() = runTest {
        players.addPlayersInOrder(listOf("Amy"))

        val error = assertThrows(DuplicateNameException::class.java) {
            kotlinx.coroutines.runBlocking { players.addPlayer("aMY", EngineConfig.MU0) }
        }
        assertEquals("aMY", error.name)
        assertEquals(1, players.players.first().size)
    }

    @Test
    fun nonAsciiNamesAreAlsoUniqueIgnoringCase() = runTest {
        players.addPlayer("Émile", 25.0)
        assertThrows(DuplicateNameException::class.java) {
            kotlinx.coroutines.runBlocking { players.addPlayer("émile", 25.0) }
        }
    }

    @Test
    fun duplicateInsideOneListAddsNobody() = runTest {
        assertThrows(DuplicateNameException::class.java) {
            kotlinx.coroutines.runBlocking { players.addPlayersInOrder(listOf("Amy", "Bob", "amy")) }
        }
        assertTrue(players.players.first().isEmpty())
    }

    @Test
    fun duplicateOfAnExistingPlayerAddsNobody() = runTest {
        players.addPlayer("Amy", 25.0)
        assertThrows(DuplicateNameException::class.java) {
            kotlinx.coroutines.runBlocking { players.addPlayersInOrder(listOf("Cal", "AMY")) }
        }
        assertEquals(listOf("Amy"), players.players.first().map { it.name })
    }

    @Test
    fun laterAddKeepsTheCallersMuAndReturnsTheId() = runTest {
        val id = players.addPlayer("  Cal ", 27.5)
        val cal = players.players.first().single()
        assertEquals(id, cal.id)
        assertEquals("Cal", cal.name) // trimmed
        assertEquals(27.5, cal.startingMu, 0.0)
    }

    @Test
    fun namesAreNormalisedBeforeComparingAndStoring() = runTest {
        players.addPlayer("Sam  Smith", 25.0)
        assertThrows(DuplicateNameException::class.java) {
            kotlinx.coroutines.runBlocking { players.addPlayer(" sam smith ", 25.0) }
        }
        players.addPlayer("Rene\u0301", 25.0) // decomposed e + accent
        assertThrows(DuplicateNameException::class.java) {
            kotlinx.coroutines.runBlocking { players.addPlayer("Ren\u00e9", 25.0) }
        }
        assertEquals(listOf("Ren\u00e9", "Sam Smith"), players.players.first().map { it.name })
    }

    // ---- Rename, deactivate, delete (the Players screen) ----------------------------------

    private suspend fun nameOf(id: String) = players.players.first().single { it.id == id }.name

    @Test
    fun renameCleansAndStoresTheNewName() = runTest {
        val id = players.addPlayer("Ottoline", 25.0)
        players.renamePlayer(id, "  Ottoline  Brisk ")
        assertEquals("Ottoline Brisk", nameOf(id))
    }

    @Test
    fun renameRefusesAnotherPlayersNameIgnoringCase() = runTest {
        val id = players.addPlayer("Ottoline", 25.0)
        players.addPlayer("Bramwell", 25.0)
        val error = assertThrows(DuplicateNameException::class.java) {
            kotlinx.coroutines.runBlocking { players.renamePlayer(id, "BRAMWELL") }
        }
        assertEquals("BRAMWELL", error.name)
        assertEquals("Ottoline", nameOf(id))
    }

    @Test
    fun renameRefusesANonAsciiClashAndAnInactivePlayersName() = runTest {
        val id = players.addPlayer("Ottoline", 25.0)
        players.addPlayer("Émile", 25.0)
        val retired = players.addPlayer("Zephyra", 25.0)
        players.setActive(retired, false)
        assertThrows(DuplicateNameException::class.java) {
            kotlinx.coroutines.runBlocking { players.renamePlayer(id, "émile") }
        }
        assertThrows(DuplicateNameException::class.java) {
            kotlinx.coroutines.runBlocking { players.renamePlayer(id, "zephyra") }
        }
    }

    @Test
    fun renameToOwnNameInAnotherCaseIsAllowed() = runTest {
        val id = players.addPlayer("émile", 25.0)
        players.renamePlayer(id, "Émile")
        assertEquals("Émile", nameOf(id))
        players.renamePlayer(id, "Émile") // unchanged: nothing to do
        assertEquals("Émile", nameOf(id))
    }

    @Test
    fun renameRefusesABlankNameOrAnUnknownPlayer() = runTest {
        val id = players.addPlayer("Ottoline", 25.0)
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking { players.renamePlayer(id, "   ") }
        }
        assertThrows(NoSuchPlayerException::class.java) {
            kotlinx.coroutines.runBlocking { players.renamePlayer("ghost", "Kazimir") }
        }
    }

    @Test
    fun setActiveHidesAndRestoresAPlayer() = runTest {
        val id = players.addPlayer("Ottoline", 25.0)
        players.setActive(id, false)
        assertEquals(false, players.players.first().single().active)
        players.setActive(id, true)
        assertEquals(true, players.players.first().single().active)
        assertThrows(NoSuchPlayerException::class.java) {
            kotlinx.coroutines.runBlocking { players.setActive("ghost", false) }
        }
    }

    @Test
    fun deleteRemovesAPlayerWhoHasNeverPlayed() = runTest {
        val id = players.addPlayer("Ottoline", 25.0)
        players.addPlayer("Bramwell", 25.0)
        players.deletePlayer(id)
        assertEquals(listOf("Bramwell"), players.players.first().map { it.name })
        assertThrows(NoSuchPlayerException::class.java) {
            kotlinx.coroutines.runBlocking { players.deletePlayer(id) }
        }
    }

    @Test
    fun deleteRefusesAPlayerInAPendingOrFinalGame() = runTest {
        val (a, b, c, d) = listOf("Ottoline", "Bramwell", "Zephyra", "Kazimir").map { players.addPlayer(it, 25.0) }
        games.savePending(1, listOf(a), listOf(b), Selection.MANUAL)
        assertThrows(PlayerHasGamesException::class.java) {
            kotlinx.coroutines.runBlocking { players.deletePlayer(a) }
        }
        games.finalise(io.github.valnrys.teambayes.engine.Outcome.DRAW, 0, 0)
        assertThrows(PlayerHasGamesException::class.java) {
            kotlinx.coroutines.runBlocking { players.deletePlayer(b) }
        }
        assertEquals(4, players.players.first().size)
        players.deletePlayer(c) // never played
        assertEquals(setOf(a, b, d), players.players.first().map { it.id }.toSet())
    }

    @Test
    fun playerIdsInGamesFollowsPendingAndFinalGames() = runTest {
        val (a, b, c, d) = listOf("Ottoline", "Bramwell", "Zephyra", "Kazimir").map { players.addPlayer(it, 25.0) }
        assertEquals(emptySet<String>(), players.playerIdsInGames.first())
        games.savePending(1, listOf(a), listOf(b), Selection.MANUAL)
        assertEquals(setOf(a, b), players.playerIdsInGames.first())
        val id = games.finalise(io.github.valnrys.teambayes.engine.Outcome.DRAW, 0, 0)
        games.savePending(2, listOf(c), listOf(d), Selection.MANUAL)
        assertEquals(setOf(a, b, c, d), players.playerIdsInGames.first())
        games.discardPending()
        games.deleteFinalGame(id)
        assertEquals(emptySet<String>(), players.playerIdsInGames.first())
    }
}
