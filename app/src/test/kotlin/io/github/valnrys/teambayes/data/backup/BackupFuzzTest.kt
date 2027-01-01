package io.github.valnrys.teambayes.data.backup

import io.github.valnrys.teambayes.data.Snapshot
import io.github.valnrys.teambayes.data.normaliseName
import io.github.valnrys.teambayes.data.replayOrder
import io.github.valnrys.teambayes.engine.Outcome
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Thousands of seeded random damages to valid files: the reader must never throw, and
 * must never accept data that breaks its own rules (checked here independently).
 */
class BackupFuzzTest {

    private val replacements = listOf(
        "null", "true", "false", "0", "-0", "-1", "1.5", "1e2", "100", "99", "1e400", "\"\"", "\"x\"", "[]", "{}",
        "[[]]", "\"2099-01-01T00:00:00Z\"", "\"1999-01-01T00:00:00Z\"", "\"p-nobody\"", "\"bibs\"", "\"draw\"",
        "\"unknown\"", "\"import\"", "NaN", "\"\\ud800\"", "\"\u0000\"", "2", "\"  \"",
    )

    @Test
    fun `damaged files never throw and never break the rules`() {
        var accepted = 0
        var refused = 0
        for (seed in 0 until 40) {
            val source = RandomSnapshots(1000 + seed).snapshot(maxPlayers = 8, maxGames = 6)
            val text = BackupCodec.encode(source, NOW, LONDON, "fuzz")
            val tokens = tokens(text)
            val random = Random(seed)
            repeat(100) {
                val damaged = damage(text, tokens, random)
                val result = try {
                    BackupCodec.decodeBytes(damaged, NOW)
                } catch (e: Throwable) {
                    throw AssertionError("seed $seed: threw on input:\n${String(damaged, Charsets.UTF_8)}", e)
                }
                when (result) {
                    is DecodeResult.Ok -> {
                        accepted++
                        checkRules(result.snapshot, result.summary.exportedAt)
                        assertEquals(result.snapshot.players.size, result.summary.players)
                        assertEquals(result.snapshot.games.size, result.summary.games)
                    }
                    is DecodeResult.Invalid -> refused++
                }
            }
        }
        // Both paths were exercised.
        assertTrue("accepted $accepted", accepted > 50)
        assertTrue("refused $refused", refused > 1000)
    }

    private fun damage(text: String, tokens: List<IntRange>, random: Random): ByteArray {
        val bytes = text.toByteArray(Charsets.UTF_8)
        return when (random.nextInt(6)) {
            0 -> bytes.copyOf().also { it[random.nextInt(it.size)] = random.nextInt(256).toByte() }
            1 -> bytes.copyOf(random.nextInt(bytes.size))
            2, 3 -> {
                val token = tokens.random(random)
                val with = if (random.nextBoolean()) replacements.random(random) else text.substring(tokens.random(random))
                text.replaceRange(token, with).toByteArray(Charsets.UTF_8)
            }
            4 -> { // delete a span
                val from = random.nextInt(bytes.size)
                bytes.copyOfRange(0, from) + bytes.copyOfRange(minOf(bytes.size, from + random.nextInt(1, 20)), bytes.size)
            }
            else -> { // swap two tokens
                val (a, b) = listOf(tokens.random(random), tokens.random(random)).sortedBy { it.first }
                if (a.last >= b.first) {
                    bytes
                } else {
                    (text.substring(0, a.first) + text.substring(b) + text.substring(a.last + 1, b.first) +
                        text.substring(a) + text.substring(b.last + 1)).toByteArray(Charsets.UTF_8)
                }
            }
        }
    }

    /** Rough token spans: strings, numbers and bare words. Enough to aim damage at values. */
    private fun tokens(text: String): List<IntRange> =
        Regex("\"(?:[^\"\\\\]|\\\\.)*\"|-?[0-9][0-9.eE+-]*|true|false|null").findAll(text).map { it.range }.toList()

    /** Every rule the reader promises, checked without the reader's own code. */
    private fun checkRules(snapshot: Snapshot, exportedAt: java.time.Instant) {
        val idRule = Regex("[A-Za-z0-9_-]{1,64}")
        val latest = maxOf(NOW, exportedAt).toEpochMilli() + FUTURE_SLACK_MS
        val players = snapshot.players
        assertTrue(players.size in 1..2000)
        assertEquals(players.size, players.map { it.id }.toSet().size)
        assertEquals(players.size, players.map { it.name.lowercase() }.toSet().size)
        assertEquals(players.sortedWith(compareBy({ it.createdAt }, { it.id })), players)
        for (p in players) {
            assertTrue(p.id, idRule.matches(p.id))
            assertEquals(normaliseName(p.name), p.name)
            assertTrue(p.name.isNotBlank() && p.name.length <= 60 && p.name.none { Character.isISOControl(it) })
            assertTrue(p.startingMu.isFinite() && p.startingMu >= 0.0 && p.startingMu <= 50.0)
            assertTrue(p.createdAt <= latest)
        }
        val known = players.map { it.id }.toSet()
        val games = snapshot.games
        assertTrue(games.size <= 50_000)
        assertEquals(games.size, games.map { it.id }.toSet().size)
        assertEquals(games.sortedWith(replayOrder), games)
        for (g in games) {
            assertTrue(idRule.matches(g.id))
            assertTrue(g.playedAt <= latest && g.createdAt <= latest)
            assertTrue(g.teamA.isNotEmpty() && g.teamB.isNotEmpty() && g.teamA.size + g.teamB.size <= 64)
            val all = (g.teamA + g.teamB).map { it.playerId }
            assertEquals(all.size, all.toSet().size)
            assertTrue(known.containsAll(all))
            assertTrue((g.teamA + g.teamB).all { it.goals in 0..99 })
            assertEquals(g.teamA.sortedBy { it.playerId }, g.teamA)
            assertEquals(g.teamB.sortedBy { it.playerId }, g.teamB)
            g.score?.let {
                assertTrue(it.a in 0..99 && it.b in 0..99)
                // A score agrees with the winner.
                val says = if (it.a > it.b) Outcome.A_WINS else if (it.b > it.a) Outcome.B_WINS else Outcome.DRAW
                assertEquals(says, g.outcome)
            }
        }
    }
}
