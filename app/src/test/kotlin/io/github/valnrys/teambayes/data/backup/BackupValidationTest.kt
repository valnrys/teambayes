package io.github.valnrys.teambayes.data.backup

import io.github.valnrys.teambayes.data.backup.BackupProblem.BadField
import io.github.valnrys.teambayes.data.backup.BackupProblem.BadGame
import io.github.valnrys.teambayes.data.backup.BackupProblem.BadPlayer
import io.github.valnrys.teambayes.data.backup.BackupProblem.DuplicateId
import io.github.valnrys.teambayes.data.backup.BackupProblem.DuplicateName
import io.github.valnrys.teambayes.data.backup.BackupProblem.NewerVersion
import io.github.valnrys.teambayes.data.backup.BackupProblem.NoPlayers
import io.github.valnrys.teambayes.data.backup.BackupProblem.NotABackup
import io.github.valnrys.teambayes.data.backup.BackupProblem.NotJson
import io.github.valnrys.teambayes.data.backup.BackupProblem.TooBig
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.engine.Outcome
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One test (or a few) per rule the reader enforces, each changing one thing in a valid file. */
class BackupValidationTest {

    private val game1Date = Instant.parse("2026-05-14T11:00:00Z")
    private val game2Date = Instant.parse("2026-12-09T12:00:00Z")

    private fun game1(reason: GameReason, name: String? = null, field: String? = null) =
        BadGame(1, game1Date, reason, playerName = name, field = field)

    // ---------------------------------------------------------------- size and encoding

    @Test
    fun `a file over 5 MB is too big`() {
        val text = encodeSample() + " ".repeat(MAX_BACKUP_BYTES)
        assertProblem(TooBig, text)
        assertEquals(DecodeResult.Invalid(TooBig), BackupCodec.decodeBytes(text.toByteArray(), NOW))
    }

    @Test
    fun `size counts UTF-8 bytes, not characters`() {
        // 2 million 3-byte characters: under the limit in chars, over it in bytes.
        val text = encodeSample() + " " + "\u20ac".repeat(2_000_000)
        assertProblem(TooBig, text)
    }

    @Test
    fun `a file just under the limit is read`() {
        val sample = encodeSample()
        val padded = sample + " ".repeat(MAX_BACKUP_BYTES - sample.length)
        assertEquals(MAX_BACKUP_BYTES, padded.toByteArray().size)
        assertOk(padded)
        (BackupCodec.decodeBytes(padded.toByteArray(), NOW) as DecodeResult.Ok)
    }

    @Test
    fun `a byte order mark is allowed, once`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val bytes = bom + encodeSample().toByteArray()
        assertEquals(SAMPLE, (BackupCodec.decodeBytes(bytes, NOW) as DecodeResult.Ok).snapshot)
        assertOk("\uFEFF" + encodeSample())
        assertProblem(NotJson, "\uFEFF\uFEFF" + encodeSample())
        assertEquals(DecodeResult.Invalid(NotJson), BackupCodec.decodeBytes(bom + bom + encodeSample().toByteArray(), NOW))
    }

    @Test
    fun `malformed UTF-8 is not JSON`() {
        val good = encodeSample().toByteArray()
        val at = good.indexOf('O'.code.toByte()) // inside "Ottoline"
        val cases = listOf(
            byteArrayOf(0xC3.toByte()), // cut-off two-byte letter
            byteArrayOf(0xC0.toByte(), 0xAF.toByte()), // overlong '/'
            byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()), // an encoded surrogate
            byteArrayOf(0xFF.toByte()),
            byteArrayOf(0xF4.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte()), // past U+10FFFF
        )
        for (bad in cases) {
            val bytes = good.copyOfRange(0, at) + bad + good.copyOfRange(at, good.size)
            assertEquals(DecodeResult.Invalid(NotJson), BackupCodec.decodeBytes(bytes, NOW))
        }
        assertEquals(DecodeResult.Invalid(NotJson), BackupCodec.decodeBytes(good.copyOf(good.size - 1) + 0xE2.toByte(), NOW))
    }

    @Test
    fun `real non-ASCII bytes are read`() {
        val text = sampleWith { player(0)["name"] = "Zoë 🦊" }
        val ok = BackupCodec.decodeBytes(text.toByteArray(Charsets.UTF_8), NOW) as DecodeResult.Ok
        assertEquals("Zoë 🦊", ok.snapshot.players.first { it.id == "p-bramwell" }.name)
    }

    // ---------------------------------------------------------------- JSON syntax

    @Test
    fun `broken JSON is refused`() {
        val sample = encodeSample()
        val cases = listOf(
            "", " ", "nope", "{", "}", "[]]", sample.dropLast(2), "$sample{}", "$sample,",
            sample.replace("\"version\": 1,", "'version': 1,"),
            sample.replace("\"version\": 1,", "\"version\": 1,,"),
            sample.replace("\"games\": [", "// comment\n\"games\": ["),
            sample.replaceFirst("\"goals\": 0\n", "\"goals\": 0,\n"), // trailing comma
            sample.replaceFirst("\"goals\": 0", "\"goals\": 00"),
            sample.replaceFirst("\"goals\": 0", "\"goals\": +0"),
            sample.replaceFirst("\"goals\": 0", "\"goals\": 0."),
            sample.replaceFirst("\"goals\": 0", "\"goals\": .5"),
            sample.replaceFirst("\"goals\": 0", "\"goals\": 1e"),
            sample.replaceFirst("\"goals\": 0", "\"goals\": zero"),
            sample.replace("\"startingMu\": 25.0", "\"startingMu\": NaN"),
            sample.replace("\"startingMu\": 25.0", "\"startingMu\": Infinity"),
            sample.replace("\"startingMu\": 25.0", "\"startingMu\": -Infinity"),
            sample.replace("true", "True"),
            sample.replace("\"Bramwell\"", "\"Bram\u0000well\""), // raw NUL in a string
            sample.replace("\"Bramwell\"", "\"Bram\nwell\""), // raw newline in a string
            sample.replace("\"Bramwell\"", "\"Bram\\xwell\""), // unknown escape
            sample.replace("\"Bramwell\"", "\"Bram\\u12\""), // short \u escape
            sample.replace("\"Bramwell\"", "\"Bram\\ud800well\""), // escaped lone surrogate
            sample.replace("\"Bramwell\"", "\"Bram\\udc00\\ud800\""), // pair in the wrong order
            sample.replace("\"Bramwell\"", "\"Bram\ud800well\""), // raw lone surrogate
            sample.replace("\"Bramwell\"", "\"Bramwell"), // unterminated
            "\u0000$sample",
            "$sample\u0000",
            sample.replace("\n", "\u000B"), // vertical tab is not JSON whitespace
            sample.replace("\n", "\u00A0"), // nor is a no-break space
        )
        for (text in cases) assertProblem(NotJson, text)
    }

    @Test
    fun `a u escape takes ASCII hex digits only`() {
        val sample = encodeSample()
        assertTrue(isStrictJson("\"\\u0041\\u00e9\\u00E9\""))
        // Fullwidth, Arabic-Indic and Devanagari digits are digits to Java, not to JSON.
        for (digits in listOf("\uFF10\uFF10\uFF14\uFF11", "\u0660\u0660\u0664\u0661", "\u0966\u0966\u096A\u0967", "00G1")) {
            assertFalse(digits, isStrictJson("\"\\u$digits\""))
            assertProblem(NotJson, sample.replace("\"Bramwell\"", "\"Bram\\u$digits\""))
        }
    }

    @Test
    fun `a key repeated anywhere is refused`() {
        val sample = encodeSample()
        assertProblem(NotJson, sample.replace("\"version\": 1,", "\"version\": 1,\n  \"version\": 1,"))
        assertProblem(NotJson, sample.replaceFirst("\"active\": true,", "\"active\": true,\n\"active\": false,"))
        assertProblem(NotJson, sample.replaceFirst("\"nonBibs\": 3", "\"nonBibs\": 3, \"bibs\": 3"))
        // The same key after unescaping is still the same key.
        assertProblem(NotJson, sample.replace("\"version\": 1,", "\"version\": 1,\n  \"vers\\u0069on\": 1,"))
        // The same key in different objects is fine.
        assertOk(sample)
    }

    @Test
    fun `nesting deeper than the limit is refused without blowing the stack`() {
        val ok = sampleWith { this["extra"] = Raw("[".repeat(MAX_JSON_DEPTH - 1) + "]".repeat(MAX_JSON_DEPTH - 1)) }
        assertProblem(BadField("extra"), ok) // deep enough but allowed: the key is what's wrong
        val tooDeep = sampleWith { this["extra"] = Raw("[".repeat(MAX_JSON_DEPTH) + "]".repeat(MAX_JSON_DEPTH)) }
        assertProblem(NotJson, tooDeep)
        assertProblem(NotJson, "[".repeat(MAX_BACKUP_BYTES - 1))
        assertProblem(NotJson, "{\"a\":".repeat(1_000_000))
    }

    @Test
    fun `a 4 MB string or number is handled`() {
        assertProblem(BadPlayer(1, "name"), sampleWith { player(0)["name"] = "x".repeat(4_000_000) })
        assertProblem(BadPlayer(1, "startingMu"), sampleWith { player(0)["startingMu"] = Raw("1" + "0".repeat(4_000_000)) })
        assertProblem(game1(GameReason.BAD_GOALS, "Ottoline"), sampleWith { game(0).entry("bibs", 0)["goals"] = Raw("9".repeat(4_000_000)) })
        // Whitespace tidied away leaves a valid name.
        val spaced = sampleWith { player(0)["name"] = "Bram" + " ".repeat(3_000_000) + "well" }
        assertEquals("Bram well", assertOk(spaced).snapshot.players.first { it.id == "p-bramwell" }.name)
    }

    // ---------------------------------------------------------------- is it a backup?

    @Test
    fun `JSON that isn't a backup`() {
        for (text in listOf("[]", "\"teambayes-backup\"", "1", "null", "{}", "{\"format\": \"something-else\", \"version\": 1}")) {
            assertProblem(NotABackup, text)
        }
        assertProblem(NotABackup, sampleWith { remove("format") })
        assertProblem(NotABackup, sampleWith { this["format"] = "TeamBayes-Backup" })
        assertProblem(NotABackup, sampleWith { this["format"] = Raw("1") })
    }

    @Test
    fun `version must be a positive whole number`() {
        assertProblem(NotABackup, sampleWith { remove("version") })
        for (bad in listOf("0", "-1", "-0", "1.0", "1e0", "true", "null", "\"1\"", "[1]")) {
            assertProblem(NotABackup, sampleWith { this["version"] = Raw(bad) })
        }
    }

    @Test
    fun `a newer version is refused, whatever the rest says`() {
        assertProblem(NewerVersion(2), sampleWith { this["version"] = Raw("2"); this["somethingNew"] = "x" })
        assertProblem(NewerVersion(Int.MAX_VALUE), sampleWith { this["version"] = Raw("99999999999999999999") })
        assertProblem(NewerVersion(2), "{\"format\": \"teambayes-backup\", \"version\": 2}")
    }

    // ---------------------------------------------------------------- top level

    @Test
    fun `an unknown or missing top-level key is refused`() {
        assertProblem(BadField("comment"), sampleWith { this["comment"] = "hi" })
        for (key in listOf("exportedAt", "exportedBy", "players", "games")) {
            assertProblem(BadField(key), sampleWith { remove(key) })
        }
    }

    @Test
    fun `top-level values must have the right type`() {
        assertProblem(BadField("exportedAt"), sampleWith { this["exportedAt"] = "yesterday" })
        assertProblem(BadField("exportedAt"), sampleWith { this["exportedAt"] = Raw("1767225600000") })
        assertProblem(BadField("exportedBy"), sampleWith { this["exportedBy"] = Raw("7") })
        assertProblem(BadField("exportedBy"), sampleWith { this["exportedBy"] = null })
        assertProblem(BadField("players"), sampleWith { this["players"] = mutableMapOf<String, Any?>() })
        assertProblem(BadField("games"), sampleWith { this["games"] = null })
    }

    @Test
    fun `at most 2,000 players and 50,000 games`() {
        assertProblem(BadField("players"), sampleWith { this["players"] = MutableList(MAX_BACKUP_PLAYERS + 1) { null } })
        assertProblem(BadField("games"), sampleWith { this["games"] = MutableList(MAX_BACKUP_GAMES + 1) { null } })
    }

    @Test
    fun `a backup needs at least one player`() {
        assertProblem(NoPlayers, sampleWith { this["players"] = mutableListOf<Any?>(); this["games"] = mutableListOf<Any?>() })
    }

    @Test
    fun `a backup with players and no games is fine`() {
        val ok = assertOk(sampleWith { this["games"] = mutableListOf<Any?>() })
        assertEquals(0, ok.summary.games)
        assertNull(ok.summary.firstPlayed)
        assertNull(ok.summary.lastPlayed)
        assertEquals(0, ok.summary.gamesWithoutScore)
    }

    @Test
    fun `the summary counts what the file holds`() {
        val ok = assertOk(encodeSample())
        assertEquals(BackupSummary(3, 2, game1Date, game2Date, NOW, 1), ok.summary)
        assertEquals(SAMPLE, ok.snapshot)
    }

    // ---------------------------------------------------------------- players

    @Test
    fun `a player entry must be an object with exactly the player keys`() {
        assertProblem(BadPlayer(2, "entry"), sampleWith { list("players")[1] = "Ottoline" })
        assertProblem(BadPlayer(1, "nickname"), sampleWith { player(0)["nickname"] = "Bram" })
        for (key in PLAYER_KEYS) assertProblem(BadPlayer(3, key), sampleWith { player(2).remove(key) })
    }

    @Test
    fun `player ids follow the id rule`() {
        for (bad in listOf("", "a".repeat(65), "p 1", "p.1", "é", "p/1")) {
            assertProblem(BadPlayer(1, "id"), renamedPlayer(bad))
        }
        assertProblem(BadPlayer(1, "id"), sampleWith { player(0)["id"] = Raw("7") })
        for (good in listOf("a", "a".repeat(64), "A-z_0-9", "0b1f7c52-1111-4a10-8a01-000000000001")) {
            assertOk(renamedPlayer(good))
        }
    }

    /** The sample with Bramwell's id changed to [id] everywhere. */
    private fun renamedPlayer(id: String) = sampleWith {
        player(0)["id"] = id
        game(0).entry("nonBibs", 0)["player"] = id
        game(1).entry("bibs", 0)["player"] = id
    }

    @Test
    fun `player ids are unique`() {
        assertProblem(DuplicateId("p-bramwell"), sampleWith { player(1)["id"] = "p-bramwell" })
    }

    @Test
    fun `names are tidied as the repository tidies them`() {
        val ok = assertOk(sampleWith {
            player(0)["name"] = "  Bram \t\u00a0 well  "
            player(1)["name"] = "E\u0301mile" // E + combining acute becomes É
        })
        val names = ok.snapshot.players.associate { it.id to it.name }
        assertEquals("Bram well", names["p-bramwell"])
        assertEquals("\u00c9mile", names["p-ottoline"])
    }

    @Test
    fun `a name must not be blank, too long or hold control characters`() {
        for (bad in listOf("", "   ", "\u00a0\t\u2003", "x".repeat(61), "Bram\u0001", "\u007f", "🦊".repeat(31))) {
            assertProblem(BadPlayer(1, "name"), sampleWith { player(0)["name"] = bad })
        }
        assertProblem(BadPlayer(1, "name"), sampleWith { player(0)["name"] = Raw("42") })
        assertProblem(BadPlayer(1, "name"), sampleWith { player(0)["name"] = null })
        for (good in listOf("x".repeat(60), "🦊".repeat(30), " " + "x".repeat(60) + " ", "B")) {
            assertOk(sampleWith { player(0)["name"] = good })
        }
    }

    @Test
    fun `names are unique ignoring case, beyond A to Z too`() {
        assertProblem(DuplicateName("OTTOLINE"), sampleWith { player(2)["name"] = "OTTOLINE" })
        assertProblem(DuplicateName("émile"), sampleWith { player(0)["name"] = "Émile"; player(1)["name"] = "émile" })
        // Written differently, the same after tidying.
        assertProblem(DuplicateName("E\u0301mile".let(::nfc)), sampleWith { player(0)["name"] = "\u00c9mile"; player(1)["name"] = "E\u0301mile" })
        assertProblem(DuplicateName("Bramwell"), sampleWith { player(1)["name"] = " Bramwell " })
    }

    private fun nfc(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC)

    @Test
    fun `active must be true or false`() {
        for (bad in listOf("\"true\"", "1", "null", "0")) {
            assertProblem(BadPlayer(1, "active"), sampleWith { player(0)["active"] = Raw(bad) })
        }
    }

    @Test
    fun `starting mu is a finite number from 0 to 50`() {
        for (bad in listOf("-0.000001", "50.0000001", "1e400", "-1e400", "\"25\"", "true", "null", "1e2")) {
            assertProblem(BadPlayer(1, "startingMu"), sampleWith { player(0)["startingMu"] = Raw(bad) })
        }
        val cases = mapOf("0" to 0.0, "50" to 50.0, "2.5e1" to 25.0, "25" to 25.0, "1E1" to 10.0, "4.9e-324" to 4.9e-324)
        for ((text, value) in cases) {
            val ok = assertOk(sampleWith { player(0)["startingMu"] = Raw(text) })
            assertEquals(value, ok.snapshot.players.first { it.id == "p-bramwell" }.startingMu, 0.0)
        }
    }

    @Test
    fun `minus zero reads and writes back as minus zero`() {
        val ok = assertOk(sampleWith { player(0)["startingMu"] = Raw("-0") })
        val mu = ok.snapshot.players.first { it.id == "p-bramwell" }.startingMu
        assertEquals((-0.0).toRawBits(), mu.toRawBits())
        val again = assertOk(BackupCodec.encode(ok.snapshot, NOW, LONDON, "x"))
        assertEquals(ok.snapshot, again.snapshot)
    }

    @Test
    fun `player createdAt must be a real time no more than a day after the file was saved`() {
        val limit = NOW.plusMillis(FUTURE_SLACK_MS)
        val goods = listOf(
            "2000-01-01T00:00:00Z", "1999-12-31T23:59:59.999Z", "1970-01-01T00:00:00.000Z", "1900-01-01T12:00:00Z",
            "0001-01-01T00:00:00Z", utcMillis(limit.toEpochMilli()),
        )
        for (good in goods) {
            assertOk(sampleWith { player(0)["createdAt"] = good })
        }
        for (bad in listOf(utcMillis(limit.toEpochMilli() + 1), "2026-11-17", "nope", "")) {
            assertProblem(BadPlayer(1, "createdAt"), sampleWith { player(0)["createdAt"] = bad })
        }
    }

    // ---------------------------------------------------------------- times

    @Test
    fun `times may use any offset, with or without fractions`() {
        val same = listOf(
            "2026-05-14T11:00:00Z",
            "2026-05-14T11:00:00.000Z",
            "2026-05-14T11:00:00.0Z",
            "2026-05-14T11:00:00.000000000Z",
            "2026-05-14T12:00:00+01:00",
            "2026-05-14T12:00:00.000+01:00",
            "2026-05-14T06:30:00-04:30",
            "2026-05-14T11:00:00+00:00",
            "2026-05-14T11:00:00-00:00",
            "2026-05-14T11:00:00.0009Z", // past the millisecond is dropped
        )
        for (text in same) {
            val ok = assertOk(sampleWith { game(0)["playedAt"] = text })
            assertEquals(text, game1Date.toEpochMilli(), ok.snapshot.games.first { it.id == "g-0001" }.playedAt)
        }
        val ok = assertOk(sampleWith { game(0)["playedAt"] = "2026-05-14T11:00:00.7Z" })
        assertEquals(game1Date.toEpochMilli() + 700, ok.snapshot.games.first { it.id == "g-0001" }.playedAt)
    }

    @Test
    fun `a time that can't be read is a bad date`() {
        val bad = listOf(
            "2026-05-14", "2026-05-14T11:00Z", "2026-05-14T11:00:00", "2026-05-14 11:00:00Z",
            "2026-05-14t11:00:00z", "2026-05-14T11:00:00+0100", "2026-05-14T11:00:00+01", "2026-02-30T12:00:00Z",
            "2026-05-14T24:00:00Z", "2026-05-14T23:59:60Z", "2026-05-14T11:00:00+19:00", "2026-05-14T11:00:00.Z",
            "2026-05-14T11:00:00.1234567890Z", "+2026-05-14T11:00:00Z", "２０２６-05-14T11:00:00Z",
        )
        for (text in bad) {
            assertProblem(BadGame(1, null, GameReason.BAD_DATE), sampleWith { game(0)["playedAt"] = text })
        }
        assertProblem(BadGame(1, null, GameReason.BAD_DATE), sampleWith { game(0)["playedAt"] = Raw("1779000000000") })
    }

    @Test
    fun `played times more than a day after the file was saved are refused, and early ones aren't`() {
        val limit = NOW.plusMillis(FUTURE_SLACK_MS)
        assertOk(sampleWith { game(0)["playedAt"] = "2000-01-01T00:00:00Z" })
        assertOk(sampleWith { game(0)["playedAt"] = utcMillis(limit.toEpochMilli()) })
        // A phone whose clock said 1970, or a game dated 1900 in the date picker: stored, so restored.
        assertOk(sampleWith { game(0)["playedAt"] = "1999-12-31T23:59:59.999Z" })
        assertOk(sampleWith { game(0)["playedAt"] = "1900-01-01T12:00:00Z" })
        val late = limit.plusMillis(1)
        assertProblem(BadGame(1, late, GameReason.FUTURE_DATE), sampleWith { game(0)["playedAt"] = utcMillis(late.toEpochMilli()) })
    }

    @Test
    fun `"the future" is measured from the later of the file's exportedAt and the reading phone's clock`() {
        // Saved by a phone whose clock was five years ahead, read on one that's right.
        val ahead = Instant.parse("2032-01-01T12:00:00Z")
        val fromFastPhone = sampleWith {
            this["exportedAt"] = utcMillis(ahead.toEpochMilli())
            game(0)["playedAt"] = utcMillis(ahead.toEpochMilli())
            game(0)["createdAt"] = utcMillis(ahead.toEpochMilli())
            player(0)["createdAt"] = utcMillis(ahead.toEpochMilli())
        }
        assertTrue(BackupCodec.decode(fromFastPhone, NOW) is DecodeResult.Ok)
        // Saved by a phone that's right, read on one whose clock is a year behind.
        assertTrue(BackupCodec.decode(encodeSample(), NOW.minusSeconds(365L * 24 * 60 * 60)) is DecodeResult.Ok)
        // Read on a phone whose clock is ahead: a game up to a day past that phone's now is fine.
        val later = NOW.plusSeconds(3L * 24 * 60 * 60)
        val text = sampleWith { game(0)["playedAt"] = utcMillis(later.toEpochMilli()) }
        assertTrue(BackupCodec.decode(text, later) is DecodeResult.Ok)
        assertTrue(BackupCodec.decode(text, NOW) is DecodeResult.Invalid)
    }

    @Test
    fun `a game's createdAt has the same rules`() {
        val late = utcMillis(NOW.toEpochMilli() + FUTURE_SLACK_MS + 1)
        assertProblem(game1(GameReason.FUTURE_DATE, field = "createdAt"), sampleWith { game(0)["createdAt"] = late })
        assertOk(sampleWith { game(0)["createdAt"] = "1999-12-31T23:59:59Z" })
        assertProblem(game1(GameReason.BAD_DATE, field = "createdAt"), sampleWith { game(0)["createdAt"] = null })
    }

    // ---------------------------------------------------------------- games

    @Test
    fun `a game entry must be an object with exactly the game keys`() {
        assertProblem(BadGame(2, null, GameReason.BAD_FIELD, field = "entry"), sampleWith { list("games")[1] = Raw("[]") })
        assertProblem(game1(GameReason.BAD_FIELD, field = "notes"), sampleWith { game(0)["notes"] = "rain" })
        for (key in GAME_KEYS) {
            val date = if (key == "playedAt") null else game2Date
            assertProblem(BadGame(2, date, GameReason.BAD_FIELD, field = key), sampleWith { game(1).remove(key) })
        }
    }

    @Test
    fun `game ids follow the id rule and are unique`() {
        for (bad in listOf("", "g".repeat(65), "g 1", Raw("1"))) {
            assertProblem(game1(GameReason.BAD_FIELD, field = "id"), sampleWith { game(0)["id"] = bad })
        }
        assertOk(sampleWith { game(0)["id"] = "g".repeat(64) })
        assertProblem(DuplicateId("g-0001"), sampleWith { game(1)["id"] = "g-0001" })
        // A player and a game may share an id: they are different things.
        assertOk(sampleWith { game(0)["id"] = "p-bramwell" })
    }

    @Test
    fun `selection must be one of the four`() {
        for (good in listOf("generated", "edited", "manual", "unknown")) assertOk(sampleWith { game(0)["selection"] = good })
        for (bad in listOf("Generated", "auto", "", null, Raw("1"))) {
            assertProblem(game1(GameReason.BAD_SELECTION), sampleWith { game(0)["selection"] = bad })
        }
    }

    @Test
    fun `source must be app or import`() {
        for (good in listOf("app", "import")) assertOk(sampleWith { game(0)["source"] = good })
        for (bad in listOf("web", "App", null)) {
            assertProblem(game1(GameReason.BAD_FIELD, field = "source"), sampleWith { game(0)["source"] = bad })
        }
    }

    @Test
    fun `winner must be bibs, nonBibs or draw`() {
        val outcomes = mapOf("bibs" to Outcome.A_WINS, "nonBibs" to Outcome.B_WINS, "draw" to Outcome.DRAW)
        for ((code, outcome) in outcomes) {
            val ok = assertOk(sampleWith { game(0)["winner"] = code })
            assertEquals(outcome, ok.snapshot.games.first { it.id == "g-0001" }.outcome)
        }
        for (bad in listOf("a", "b", "nonbibs", "Draw", null, Raw("0"))) {
            assertProblem(game1(GameReason.BAD_WINNER), sampleWith { game(0)["winner"] = bad })
        }
    }

    @Test
    fun `a score that says a different result from the winner is refused, naming the game`() {
        // Game 2 is a 3-3 draw.
        for (winner in listOf("bibs", "nonBibs")) {
            assertProblem(BadGame(2, game2Date, GameReason.SCORE_NOT_WINNER), sampleWith { game(1)["winner"] = winner })
        }
        assertProblem(
            BadGame(2, game2Date, GameReason.SCORE_NOT_WINNER),
            sampleWith { game(1)["score"] = Raw("{\"bibs\": 4, \"nonBibs\": 3}") },
        )
        // With no score, any winner stands: it's the only result there is.
        for (winner in listOf("bibs", "nonBibs", "draw")) {
            val ok = assertOk(sampleWith { game(1)["score"] = null; game(1)["winner"] = winner })
            assertNull(ok.snapshot.games.first { it.id == "g-0002" }.score)
        }
    }

    @Test
    fun `a score is null or two whole numbers from 0 to 99`() {
        val bad = listOf(
            "{\"bibs\": 3}", "{\"bibs\": 3, \"nonBibs\": 100}", "{\"bibs\": -1, \"nonBibs\": 3}",
            "{\"bibs\": 1.0, \"nonBibs\": 3}", "{\"bibs\": \"3\", \"nonBibs\": 3}", "{\"bibs\": 3, \"nonBibs\": null}",
            "{\"bibs\": 3, \"nonBibs\": 3, \"extra\": 0}", "{\"a\": 3, \"b\": 3}", "[3, 3]", "\"3-3\"", "0", "{}",
        )
        for (text in bad) assertProblem(BadGame(2, game2Date, GameReason.BAD_SCORE), sampleWith { game(1)["score"] = Raw(text) })
        val ok = assertOk(sampleWith { game(1)["score"] = Raw("{\"nonBibs\": 99, \"bibs\": 0}"); game(1)["winner"] = "nonBibs" })
        assertEquals(Score(0, 99), ok.snapshot.games.first { it.id == "g-0002" }.score)
    }

    @Test
    fun `both sides need players`() {
        assertProblem(BadGame(2, game2Date, GameReason.EMPTY_SIDE, field = "bibs"), sampleWith { game(1)["bibs"] = mutableListOf<Any?>() })
        assertProblem(BadGame(2, game2Date, GameReason.EMPTY_SIDE, field = "nonBibs"), sampleWith { game(1)["nonBibs"] = mutableListOf<Any?>() })
        assertProblem(BadGame(2, game2Date, GameReason.BAD_FIELD, field = "nonBibs"), sampleWith { game(1)["nonBibs"] = null })
    }

    @Test
    fun `a side entry has exactly a player id and goals`() {
        assertProblem(game1(GameReason.BAD_FIELD, field = "bibs"), sampleWith { game(0).list("bibs")[0] = "p-ottoline" })
        assertProblem(game1(GameReason.BAD_FIELD, field = "bibs"), sampleWith { game(0).entry("bibs", 0)["assists"] = Raw("1") })
        assertProblem(game1(GameReason.BAD_FIELD, field = "nonBibs"), sampleWith { game(0).entry("nonBibs", 0).remove("goals") })
        assertProblem(game1(GameReason.BAD_FIELD, field = "bibs"), sampleWith { game(0).entry("bibs", 0)["player"] = Raw("3") })
    }

    @Test
    fun `every player in a game is in the file`() {
        assertProblem(game1(GameReason.UNKNOWN_PLAYER), sampleWith { game(0).entry("bibs", 1)["player"] = "p-nobody" })
        assertProblem(game1(GameReason.UNKNOWN_PLAYER), sampleWith { game(0).entry("bibs", 1)["player"] = "not an id!" })
    }

    @Test
    fun `no player twice in a game`() {
        assertProblem(game1(GameReason.PLAYER_TWICE, "Ottoline"), sampleWith { game(0).entry("bibs", 1)["player"] = "p-ottoline" })
        assertProblem(game1(GameReason.PLAYER_TWICE, "Bramwell"), sampleWith { game(0).entry("bibs", 0)["player"] = "p-bramwell" })
    }

    @Test
    fun `goals are whole numbers from 0 to 99, written plainly`() {
        for (bad in listOf("100", "-1", "1.5", "1.0", "1e0", "1e2", "-0", "0.0", "\"1\"", "true", "null")) {
            assertProblem(game1(GameReason.BAD_GOALS, "Ottoline"), sampleWith { game(0).entry("bibs", 0)["goals"] = Raw(bad) })
        }
        val ok = assertOk(sampleWith { game(0).entry("bibs", 0)["goals"] = Raw("99") })
        assertEquals(99, ok.snapshot.games.first { it.id == "g-0001" }.teamA.first { it.playerId == "p-ottoline" }.goals)
    }

    @Test
    fun `at most 64 players in a game`() {
        fun withPlayers(count: Int) = sampleWith {
            val players = list("players")
            val bibs = game(1).list("bibs")
            for (i in 0 until count - 2) {
                players.add(mutableMapOf<String, Any?>("id" to "x$i", "name" to "Extra $i", "active" to true, "startingMu" to Raw("25.0"), "createdAt" to "2026-11-17T19:02:41.007Z"))
                bibs.add(mutableMapOf<String, Any?>("player" to "x$i", "goals" to Raw("0")))
            }
        }
        assertEquals(64, assertOk(withPlayers(64)).snapshot.games.first { it.id == "g-0002" }.let { it.teamA.size + it.teamB.size })
        assertProblem(BadGame(2, game2Date, GameReason.TOO_MANY_PLAYERS), withPlayers(65))
        assertProblem(BadGame(2, game2Date, GameReason.TOO_MANY_PLAYERS), withPlayers(70))
    }

    @Test
    fun `uneven teams are fine`() {
        val ok = assertOk(encodeSample())
        val game = ok.snapshot.games.first { it.id == "g-0001" }
        assertEquals(2, game.teamA.size)
        assertEquals(1, game.teamB.size)
    }

    // ---------------------------------------------------------------- order

    @Test
    fun `the first problem in the file is the one reported`() {
        // Players are read before games, and in file order.
        val text = sampleWith {
            game(0)["winner"] = "nobody"
            player(2)["active"] = null
            player(1)["startingMu"] = Raw("99")
        }
        assertProblem(BadPlayer(2, "startingMu"), text)
        assertProblem(BadGame(2, game2Date, GameReason.BAD_WINNER), sampleWith { game(1)["winner"] = "x"; game(1)["score"] = Raw("1") })
    }

    @Test
    fun `any order in the file reads back in the repository's order`() {
        val text = sampleWith {
            list("players").reverse()
            list("games").reverse()
            game(1).list("bibs").reverse() // g-0001, now second
        }
        assertEquals(SAMPLE, assertOk(text).snapshot)
    }
}
