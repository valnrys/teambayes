package io.github.valnrys.teambayes.data.backup

import io.github.valnrys.teambayes.data.currentRatings
import io.github.valnrys.teambayes.data.standingsOf
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Writing then reading gives back exactly what was written, ratings and all. */
class BackupRoundTripTest {

    @Test
    fun `the same data always gives the same text`() {
        val once = encodeSample()
        assertEquals(once, encodeSample())
        // Input order and the zone don't matter.
        val shuffled = SAMPLE.copy(players = SAMPLE.players.reversed(), games = SAMPLE.games.reversed())
        assertEquals(once, BackupCodec.encode(shuffled, NOW, ZoneId.of("Pacific/Kiritimati"), "TeamBayes test"))
        // Only exportedAt and exportedBy change.
        val later = BackupCodec.encode(SAMPLE, Instant.parse("2027-02-03T04:05:06Z"), LONDON, "Other")
        val differing = once.lines().zip(later.lines()).filter { (a, b) -> a != b }.map { it.first.trim().substringBefore(':') }
        assertEquals(listOf("\"exportedAt\"", "\"exportedBy\""), differing)
        assertTrue(later.contains("\"exportedAt\": \"2027-02-03T04:05:06.000Z\""))
    }

    @Test
    fun `decode of encode is the snapshot`() {
        assertEquals(SAMPLE, assertOk(encodeSample()).snapshot)
    }

    @Test
    fun `300 random snapshots round-trip exactly, ratings included`() {
        repeat(300) { seed ->
            val original = RandomSnapshots(seed).snapshot()
            val text = BackupCodec.encode(original, NOW, LONDON, "TeamBayes property test")
            val decoded = when (val result = BackupCodec.decodeBytes(text.toByteArray(Charsets.UTF_8), NOW)) {
                is DecodeResult.Ok -> result
                is DecodeResult.Invalid -> throw AssertionError("seed $seed: refused with ${result.problem}\n$text")
            }
            val expected = canonical(original)
            assertEquals("seed $seed", expected, decoded.snapshot)
            // Bit-for-bit: data class equality compares doubles exactly, and so does this.
            expected.players.zip(decoded.snapshot.players).forEach { (a, b) ->
                assertEquals("seed $seed", a.startingMu.toRawBits(), b.startingMu.toRawBits())
            }
            // Against the canonical order, which is how the repository reads games back: the
            // engine's sums run in side order, so a shuffled side can differ in the last bit.
            assertEquals("seed $seed", currentRatings(expected.players, expected.games), currentRatings(decoded.snapshot.players, decoded.snapshot.games))
            assertEquals("seed $seed", standingsOf(expected.players, expected.games), standingsOf(decoded.snapshot.players, decoded.snapshot.games))
            // Stable: the decoded snapshot writes the same bytes again.
            assertEquals("seed $seed", text, BackupCodec.encode(decoded.snapshot, NOW, LONDON, "TeamBayes property test"))
            assertEquals(original.games.count { it.score == null }, decoded.summary.gamesWithoutScore)
        }
    }

    @Test
    fun `the encoder escapes only what JSON needs`() {
        val odd = SAMPLE.copy(players = SAMPLE.players.map { if (it.id == "p-bramwell") it.copy(name = "Zoë \"Z\" \\ 🦊") else it })
        val text = encodeSample(odd)
        assertTrue(text.contains("\"name\": \"Zoë \\\"Z\\\" \\\\ 🦊\""))
        assertEquals(odd, assertOk(text).snapshot)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a non-finite starting mu can't be written`() {
        encodeSample(SAMPLE.copy(players = SAMPLE.players.map { it.copy(startingMu = Double.NaN) }))
    }
}
