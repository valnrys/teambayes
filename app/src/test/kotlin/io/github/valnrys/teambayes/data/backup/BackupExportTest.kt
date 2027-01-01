package io.github.valnrys.teambayes.data.backup

import io.github.valnrys.teambayes.data.FinalGame
import io.github.valnrys.teambayes.data.GameSource
import io.github.valnrys.teambayes.data.PlayerGoals
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.data.Snapshot
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.data.normaliseName
import io.github.valnrys.teambayes.engine.Outcome
import java.time.Instant
import java.util.UUID
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An app can always restore its own export: whatever the repository holds either becomes a
 * file that reads back exactly, or export refuses and says why. Nothing in between.
 */
class BackupExportTest {

    private val year = 365L * 24 * 60 * 60 * 1000

    @Test
    fun `anything the repository can hold either exports to a file that restores, or export says why`() {
        var ready = 0
        var refused = 0
        repeat(300) { seed ->
            val random = Random(seed)
            val exportedAt = Instant.ofEpochMilli(random.nextLong(ms("1971-01-01T00:00:00Z"), ms("2099-01-01T00:00:00Z")))
            // A third keep to what the screens can make, so both outcomes are well exercised.
            val snapshot = holdable(random, exportedAt.toEpochMilli(), withinAppRules = seed % 3 == 0)
            when (val result = BackupCodec.export(snapshot, exportedAt, LONDON, "TeamBayes export test")) {
                is ExportResult.Ready -> {
                    ready++
                    // Read back on this phone, on one whose clock is years behind, and on one years ahead.
                    for (now in listOf(exportedAt, exportedAt.minusMillis(20 * year), exportedAt.plusMillis(20 * year))) {
                        val decoded = BackupCodec.decodeBytes(result.bytes, now)
                        if (decoded !is DecodeResult.Ok) throw AssertionError("seed $seed, read at $now: $decoded")
                        assertEquals("seed $seed", canonical(snapshot), decoded.snapshot)
                    }
                }
                is ExportResult.Refused -> {
                    refused++
                    // The reason is exactly what a restore of that file would have said.
                    // Export stamps the file with the latest time in it, if that's later than the clock.
                    val stamp = maxOf(exportedAt, Instant.ofEpochMilli(latestTime(snapshot)))
                    val text = BackupCodec.encode(snapshot, stamp, LONDON, "TeamBayes export test")
                    assertEquals("seed $seed", DecodeResult.Invalid(result.problem), BackupCodec.decode(text, stamp))
                    assertTrue("seed $seed: dates never stop an export", (result.problem as? BackupProblem.BadGame)?.reason != GameReason.FUTURE_DATE)
                }
            }
        }
        assertTrue("ready $ready", ready > 50)
        assertTrue("refused $refused", refused > 50)
    }

    @Test
    fun `a phone whose clock is wrong, in either direction, can always restore its own export`() {
        repeat(300) { seed ->
            val random = Random(seed)
            // The clock says anything from 1971 to 2099, and the data was all made by it.
            val clock = random.nextLong(ms("1971-01-01T00:00:00Z"), ms("2099-01-01T00:00:00Z"))
            val snapshot = holdable(random, clock, withinAppRules = true)
            val result = BackupCodec.export(snapshot, Instant.ofEpochMilli(clock), LONDON, "TeamBayes export test")
            if (result !is ExportResult.Ready) throw AssertionError("seed $seed: export refused with $result")
            // Restored on a phone whose clock is right.
            val decoded = BackupCodec.decodeBytes(result.bytes, NOW)
            if (decoded !is DecodeResult.Ok) throw AssertionError("seed $seed: $decoded")
            assertEquals("seed $seed", canonical(snapshot), decoded.snapshot)
        }
    }

    @Test
    fun `a phone with no players can't make a backup, and export says so`() {
        assertEquals(ExportResult.Refused(BackupProblem.NoPlayers), BackupCodec.export(Snapshot(emptyList(), emptyList()), NOW, LONDON, "x"))
    }

    @Test
    fun `a clock put back after a game was saved still exports, stamped with the game's time`() {
        val game = SAMPLE.games.last()
        val clock = Instant.ofEpochMilli(game.createdAt - 2 * 24 * 60 * 60 * 1000)
        val result = BackupCodec.export(SAMPLE, clock, LONDON, "x")
        if (result !is ExportResult.Ready) throw AssertionError("$result")
        assertEquals(Instant.ofEpochMilli(SAMPLE.games.maxOf { maxOf(it.createdAt, it.playedAt) }), result.summary.exportedAt)
        val decoded = BackupCodec.decodeBytes(result.bytes, clock)
        if (decoded !is DecodeResult.Ok) throw AssertionError("$decoded")
        assertEquals(canonical(SAMPLE), decoded.snapshot)
    }

    @Test
    fun `a backup from a fast-clock phone, restored on a right-clock phone, backs up and restores again`() {
        repeat(100) { seed ->
            val random = Random(seed)
            // Phone 1's clock runs anywhere from a week to ten years fast.
            val fast = NOW.toEpochMilli() + random.nextLong(7L * 24 * 60 * 60 * 1000, 10 * year)
            val made = holdable(random, fast, withinAppRules = true)
            val file = BackupCodec.export(made, Instant.ofEpochMilli(fast), LONDON, "phone 1") as ExportResult.Ready
            // Phone 2, with the right time, restores it (the reader allows the file's own future).
            val restored = (BackupCodec.decodeBytes(file.bytes, NOW) as DecodeResult.Ok).snapshot
            // Then backs up what it now holds, and that file restores, on phone 2 and elsewhere.
            val again = BackupCodec.export(restored, NOW, LONDON, "phone 2")
            if (again !is ExportResult.Ready) throw AssertionError("seed $seed: $again")
            for (now in listOf(NOW, NOW.minusMillis(5 * year))) {
                val decoded = BackupCodec.decodeBytes(again.bytes, now)
                if (decoded !is DecodeResult.Ok) throw AssertionError("seed $seed at $now: $decoded")
                assertEquals("seed $seed", restored, decoded.snapshot)
            }
        }
    }

    private fun latestTime(snapshot: Snapshot): Long =
        (snapshot.players.map { it.createdAt } + snapshot.games.flatMap { listOf(it.playedAt, it.createdAt) }).maxOrNull() ?: 0L

    /**
     * A snapshot the repository could hold, made with a phone clock reading [clockMs]. The
     * repository checks less than a backup does: a name is tidied and unique ignoring case,
     * a starting mu is finite, and that's all. So, unless [withinAppRules], some of these
     * break a backup's rules: a long name or one with a control character, a mu outside 0
     * to 50, over 99 goals, or over 64 players in a game. Some games are saved after the
     * clock was put back, which export must still accept. With [withinAppRules], only what the app's own screens can make: the clock
     * is wrong but never goes backwards, and games can be dated as far back as 1900.
     */
    private fun holdable(random: Random, clockMs: Long, withinAppRules: Boolean = false): Snapshot {
        fun chance(oneIn: Int) = !withinAppRules && random.nextInt(oneIn) == 0
        val taken = HashSet<String>()
        val players = List(random.nextInt(if (withinAppRules) 1 else 0, 12)) { i ->
            var name: String
            do {
                val raw = buildString {
                    append(listOf("Ottoline", "Bramwell", "Zoë", "E\u0301mile", "Perpetua", "İlkay", "ß", "Σίσυφος").random(random))
                    append(' ')
                    append(i)
                    if (chance(8)) append("\u0007") // pasted, say; no keyboard types one
                    if (chance(8)) append("x".repeat(random.nextInt(50, 80)))
                }
                name = normaliseName(raw)
            } while (!taken.add(name.lowercase()))
            StoredPlayer(
                id = UUID(random.nextLong(), random.nextLong()).toString(),
                name = name,
                active = random.nextBoolean(),
                startingMu = if (chance(10)) random.nextDouble(-100.0, 100.0) else random.nextDouble(0.0, 50.0),
                createdAt = clockMs - random.nextLong(0, 5 * year),
            )
        }
        val games = if (players.size < 2) emptyList() else List(random.nextInt(0, 10)) {
            val pool = players.shuffled(random)
            val total = random.nextInt(2, pool.size + 1)
            val bibs = random.nextInt(1, total)
            val goalsCap = if (chance(10)) 150 else 99
            fun side(from: List<StoredPlayer>) = from.map { PlayerGoals(it.id, random.nextInt(0, goalsCap + 1)) }
            val createdAt = if (chance(10)) clockMs + random.nextLong(2, 30) * 24 * 60 * 60 * 1000 else clockMs - random.nextLong(0, 5 * year)
            // A day picked in the date picker: up to today, as far back as 1900.
            val playedAt = if (random.nextInt(10) == 0) ms("1900-01-01T12:00:00Z") else createdAt - random.nextLong(0, year)
            val score = if (random.nextInt(4) == 0) null else Score(random.nextInt(0, goalsCap + 1), random.nextInt(0, goalsCap + 1))
            // The screens make the winner follow a score; only a game with none has a chosen one.
            // Outside them, a stored row could say anything.
            val outcome = if (score != null && !chance(5)) winnerOf(score) else Outcome.entries.random(random)
            FinalGame(
                id = UUID(random.nextLong(), random.nextLong()).toString(),
                playedAt = playedAt,
                createdAt = createdAt,
                selection = Selection.entries.random(random),
                source = GameSource.entries.random(random),
                outcome = outcome,
                score = score,
                teamA = side(pool.subList(0, bibs)),
                teamB = side(pool.subList(bibs, total)),
            )
        }
        // More than 64 in one game: a big club ticking everyone.
        val crowd = if (chance(15) && players.size >= 2) {
            val extra = List(64) { i ->
                StoredPlayer(UUID(random.nextLong(), random.nextLong()).toString(), "Crowd $i", true, 25.0, clockMs - year)
            }
            val everyone = players + extra
            val game = FinalGame(
                id = UUID(random.nextLong(), random.nextLong()).toString(),
                playedAt = clockMs - year,
                createdAt = clockMs - year,
                selection = Selection.MANUAL,
                source = GameSource.APP,
                outcome = Outcome.DRAW,
                score = Score(0, 0),
                teamA = everyone.take(everyone.size / 2).map { PlayerGoals(it.id, 0) },
                teamB = everyone.drop(everyone.size / 2).map { PlayerGoals(it.id, 0) },
            )
            Snapshot(everyone, games + game)
        } else {
            null
        }
        return crowd ?: Snapshot(players, games)
    }
}
