package io.github.valnrys.teambayes.data.backup

import io.github.valnrys.teambayes.data.FormResult
import io.github.valnrys.teambayes.data.Snapshot
import io.github.valnrys.teambayes.data.currentRatings
import io.github.valnrys.teambayes.data.replayOrder
import io.github.valnrys.teambayes.data.standingsOf
import io.github.valnrys.teambayes.data.toEngineGame
import io.github.valnrys.teambayes.engine.EngineConfig
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.engine.replay
import kotlin.math.abs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The contract between the laptop converter and the phone, on invented data only.
 *
 * Three committed files, all made from `tools/webimport/testdata/web-dump-invented.json`:
 * - `backup/expected-backup.json`: what `convert.py` writes (a copy; a Python test keeps it identical).
 * - `backup/expected-reference-tallies.json`: each player's games, W/D/L, goals and form, worked
 *   out from the dump the web's way.
 * - `fixtures/webimport-replay.json`: openskill 6.2.0's mu and sigma after replaying the same games
 *   (`tools/fixtures/generate_webimport.py`).
 *
 * The phone must read the first, and replaying it must agree with the other two. If a number is
 * off, the Kotlin is wrong: don't loosen the tolerance or edit a fixture.
 */
class WebImportContractTest {

    private fun resource(path: String): String =
        requireNotNull(javaClass.getResource(path)) { "missing test resource $path" }.readText()

    private val backupBytes: ByteArray = resource("/backup/expected-backup.json").toByteArray(Charsets.UTF_8)
    private val tallies: JsonObject = Json.parseToJsonElement(resource("/backup/expected-reference-tallies.json")).jsonObject
    private val fixture: JsonObject = Json.parseToJsonElement(resource("/fixtures/webimport-replay.json")).jsonObject

    private val snapshot: Snapshot = when (val r = BackupCodec.decodeBytes(backupBytes, NOW)) {
        is DecodeResult.Ok -> r.snapshot
        is DecodeResult.Invalid -> throw AssertionError("The phone refused the converter's file: ${r.problem}")
    }

    /** The tolerance the engine's fixture tests use (tools/fixtures/README.md): 1e-9 absolute or relative. */
    private fun close(actual: Double, expected: Double): Boolean {
        val d = abs(actual - expected)
        if (abs(expected) < 1e-9) return d <= 1e-9 * abs(expected)
        return d <= 1e-9 || d <= 1e-9 * abs(expected)
    }

    @Test
    fun `the phone accepts the converter's file`() {
        val ok = assertOk(String(backupBytes, Charsets.UTF_8))
        assertEquals(14, ok.snapshot.players.size)
        assertEquals(27, ok.snapshot.games.size)
        assertEquals(20, ok.summary.gamesWithoutScore)
    }

    @Test
    fun `web players start at 25, as the fixture assumes, and the engine is unchanged`() {
        assertTrue(snapshot.players.all { it.startingMu == EngineConfig.MU0 })
        assertEquals(25.0, EngineConfig.MU0, 0.0)
    }

    @Test
    fun `mu and sigma match openskill for every player`() {
        val ratings = currentRatings(snapshot.players, snapshot.games)
        val expected = fixture.getValue("players").jsonArray.map { it.jsonObject }
        assertEquals(snapshot.players.map { it.id }.toSet(), expected.map { it.getValue("id").jsonPrimitive.content }.toSet())
        var worst = 0.0
        val failures = mutableListOf<String>()
        for (e in expected) {
            val id = e.getValue("id").jsonPrimitive.content
            val mu = e.getValue("mu").jsonPrimitive.double
            val sigma = e.getValue("sigma").jsonPrimitive.double
            val ours = ratings.getValue(id)
            worst = maxOf(worst, abs(ours.mu - mu), abs(ours.sigma - sigma))
            if (!close(ours.mu, mu)) failures += "$id mu: phone ${ours.mu}, openskill $mu"
            if (!close(ours.sigma, sigma)) failures += "$id sigma: phone ${ours.sigma}, openskill $sigma"
        }
        println("WebImportContractTest: largest |phone - openskill| over mu and sigma = $worst")
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `games played match the fixture`() {
        val standings = standingsOf(snapshot.players, snapshot.games).associateBy { it.player.id }
        for (e in fixture.getValue("players").jsonArray.map { it.jsonObject }) {
            val id = e.getValue("id").jsonPrimitive.content
            assertEquals(id, e.getValue("games").jsonPrimitive.int, standings.getValue(id).gamesPlayed)
        }
    }

    @Test
    fun `games, wins, draws, losses, goals and form match the reference tallies exactly`() {
        val standings = standingsOf(snapshot.players, snapshot.games).associateBy { it.player.id }
        assertEquals(tallies.keys, standings.keys)
        for ((id, t) in tallies) {
            val want = t.jsonObject
            val got = standings.getValue(id)
            assertEquals("$id games", want.getValue("games").jsonPrimitive.int, got.gamesPlayed)
            assertEquals("$id wins", want.getValue("wins").jsonPrimitive.int, got.wins)
            assertEquals("$id draws", want.getValue("draws").jsonPrimitive.int, got.draws)
            assertEquals("$id losses", want.getValue("losses").jsonPrimitive.int, got.losses)
            assertEquals("$id goals", want.getValue("goals").jsonPrimitive.int, got.goals)
            val form = got.form.map {
                when (it) {
                    FormResult.WIN -> "w"
                    FormResult.DRAW -> "d"
                    FormResult.LOSS -> "l"
                }
            }
            assertEquals("$id form", want.getValue("form").jsonArray.map { it.jsonPrimitive.content }, form)
        }
    }

    @Test
    fun `the games replay in the order the fixture assumed, same-day games included`() {
        val fixtureGames = fixture.getValue("games").jsonArray.map { it.jsonObject }
        val fixtureOrder = fixtureGames.map { it.getValue("id").jsonPrimitive.content }

        // The decoded snapshot, sorted the way the phone sorts.
        assertEquals(fixtureOrder, snapshot.games.sortedWith(replayOrder).map { it.id })
        // The file's own order, too.
        assertEquals(fixtureOrder, snapshot.games.map { it.id })

        // Same-day games really are in the data, and the phone tells them apart by createdAt.
        val byDay = snapshot.games.groupBy { it.playedAt }.filterValues { it.size > 1 }
        assertTrue("the invented data should have two games on one day", byDay.isNotEmpty())
        byDay.values.forEach { day -> assertEquals(day.size, day.map { it.createdAt }.toSet().size) }

        // The engine itself saw each player's games in that order.
        val history = replay(
            snapshot.players.associate { it.id to io.github.valnrys.teambayes.engine.Rating(it.startingMu, EngineConfig.SIGMA0) },
            snapshot.games.reversed().map { it.toEngineGame() }, // deliberately scrambled input
        ).history
        val rank = fixtureOrder.withIndex().associate { (i, id) -> id to i }
        for ((player, points) in history) {
            val ranks = points.map { rank.getValue(it.gameId) }
            assertEquals("$player", ranks.sorted(), ranks)
        }

        // Each game's sides and winner are what the fixture replayed.
        for ((game, f) in snapshot.games.zip(fixtureGames)) {
            val teams = f.getValue("teams").jsonArray.map { side -> side.jsonArray.map { it.jsonPrimitive.content } }
            assertEquals(game.id, teams[0], game.teamA.map { it.playerId })
            assertEquals(game.id, teams[1], game.teamB.map { it.playerId })
            assertEquals(game.id, f.getValue("winner").jsonPrimitive.content, game.outcome.asBackupWinner())
            assertEquals(game.id, f.getValue("n").jsonPrimitive.int, game.teamA.size + game.teamB.size)
        }
    }

    @Test
    fun `encoding the decoded snapshot and decoding it again gives the same snapshot`() {
        val again = BackupCodec.encode(snapshot, NOW, LONDON, "contract test")
        assertEquals(snapshot, assertOk(again).snapshot)
        // And a second round changes nothing: the phone's own output is stable.
        assertEquals(again, BackupCodec.encode(assertOk(again).snapshot, NOW, LONDON, "contract test"))
    }

    private fun Outcome.asBackupWinner(): String = when (this) {
        Outcome.A_WINS -> "bibs"
        Outcome.B_WINS -> "nonBibs"
        Outcome.DRAW -> "draw"
    }
}
