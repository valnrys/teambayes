package io.github.valnrys.teambayes.data.backup

import io.github.valnrys.teambayes.data.GameSource
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.engine.Outcome
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The web-import converter's output (tools/webimport/testdata/expected-backup.json, copied
 * here; invented names only) must read as it is, and the codec must write the same layout.
 */
class BackupGoldenTest {

    private val golden: String =
        requireNotNull(javaClass.getResource("/backup/expected-backup.json")) { "golden file missing" }.readText()

    @Test
    fun `the converter's file reads as a valid backup`() {
        val ok = assertOk(golden)
        assertEquals(14, ok.summary.players)
        assertEquals(27, ok.summary.games)
        assertEquals(19, ok.summary.gamesWithoutScore)
        assertEquals(Instant.parse("2026-03-05T12:00:00Z"), ok.summary.firstPlayed)
        assertEquals(Instant.parse("2026-12-17T12:00:00Z"), ok.summary.lastPlayed)
        assertEquals(Instant.parse("2027-01-01T18:30:05.120Z"), ok.summary.exportedAt)

        val players = ok.snapshot.players
        assertEquals("Ottoline", players.first().name)
        assertEquals(1, players.count { !it.active })
        assertTrue(players.all { it.startingMu == 25.0 })

        val first = ok.snapshot.games.first()
        assertEquals("c0de0000-2222-4b20-9b02-000000000001", first.id)
        assertEquals(Selection.UNKNOWN, first.selection)
        assertEquals(GameSource.IMPORT, first.source)
        assertEquals(Outcome.B_WINS, first.outcome)
        assertNull(first.score)
        assertTrue(ok.snapshot.games.any { it.score != null && it.score != Score(0, 0) })
    }

    @Test
    fun `re-encoding gives the converter's layout, line for line`() {
        val ok = assertOk(golden)
        val again = BackupCodec.encode(ok.snapshot, Instant.parse("2027-01-01T18:30:05.120Z"), LONDON, "TeamBayes web import")
        val expected = golden.lines()
        val actual = again.lines()
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEachIndexed { i, (e, a) ->
            if (e.trimStart().startsWith("\"playedAt\"")) {
                // The converter writes local noon with its offset; the phone writes UTC.
                val key = "      \"playedAt\": \""
                assertTrue(a.startsWith(key))
                val ours = Instant.parse(a.removePrefix(key).removeSuffix("\","))
                val theirs = java.time.OffsetDateTime.parse(e.removePrefix(key).removeSuffix("\",")).toInstant()
                assertEquals("line ${i + 1}", theirs, ours)
            } else {
                assertEquals("line ${i + 1}", e, a)
            }
        }
        assertTrue(again.endsWith("}\n") && !again.endsWith("\n\n"))
        assertTrue(!again.contains('\r'))
    }

    @Test
    fun `reading the re-encoded file gives the same snapshot`() {
        val ok = assertOk(golden)
        val again = BackupCodec.encode(ok.snapshot, NOW, LONDON, "x")
        assertEquals(ok.snapshot, assertOk(again).snapshot)
    }

    @Test
    fun `the sample encodes as the plan's example, in UTC`() {
        val text = encodeSample()
        val expected = """
            {
              "format": "teambayes-backup",
              "version": 1,
              "exportedAt": "2027-01-01T18:30:05.120Z",
              "exportedBy": "TeamBayes test",
              "players": [
                {
                  "id": "p-bramwell",
                  "name": "Bramwell",
                  "active": true,
                  "startingMu": 25.0,
                  "createdAt": "2026-11-17T19:02:41.007Z"
                },
                {
                  "id": "p-ottoline",
                  "name": "Ottoline",
                  "active": true,
                  "startingMu": 33.333333333333336,
                  "createdAt": "2026-11-17T19:02:41.007Z"
                },
                {
                  "id": "p-perpetua",
                  "name": "Perpetua",
                  "active": false,
                  "startingMu": 16.666666666666668,
                  "createdAt": "2026-11-17T19:02:41.007Z"
                }
              ],
              "games": [
                {
                  "id": "g-0001",
                  "playedAt": "2026-05-14T11:00:00.000Z",
                  "createdAt": "2026-07-22T14:03:24.665Z",
                  "selection": "unknown",
                  "source": "import",
                  "winner": "bibs",
                  "score": null,
                  "bibs": [
                    {
                      "player": "p-ottoline",
                      "goals": 0
                    },
                    {
                      "player": "p-perpetua",
                      "goals": 0
                    }
                  ],
                  "nonBibs": [
                    {
                      "player": "p-bramwell",
                      "goals": 0
                    }
                  ]
                },
                {
                  "id": "g-0002",
                  "playedAt": "2026-12-09T12:00:00.000Z",
                  "createdAt": "2026-12-09T21:40:12.301Z",
                  "selection": "generated",
                  "source": "app",
                  "winner": "draw",
                  "score": {
                    "bibs": 3,
                    "nonBibs": 3
                  },
                  "bibs": [
                    {
                      "player": "p-bramwell",
                      "goals": 3
                    }
                  ],
                  "nonBibs": [
                    {
                      "player": "p-ottoline",
                      "goals": 3
                    }
                  ]
                }
              ]
            }
        """.trimIndent() + "\n"
        assertEquals(expected, text)
    }
}
