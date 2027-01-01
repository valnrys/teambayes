package io.github.valnrys.teambayes.data.backup

import io.github.valnrys.teambayes.data.FinalGame
import io.github.valnrys.teambayes.data.GameSource
import io.github.valnrys.teambayes.data.PlayerGoals
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.data.Snapshot
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.data.normaliseName
import io.github.valnrys.teambayes.data.replayOrder
import io.github.valnrys.teambayes.data.toCode
import io.github.valnrys.teambayes.engine.Outcome
import io.github.valnrys.teambayes.matchday.MAX_NAME_LENGTH
import java.time.DateTimeException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Checks a parsed backup, whole, and turns it into a Snapshot. Strict: exact JSON types,
// exact keys, every limit. The first problem found (in file order) is reported.

/** The top-level keys of a version-1 file, in the order they are written. */
internal val TOP_KEYS = listOf("format", "version", "exportedAt", "exportedBy", "players", "games")

/** A version-1 player's keys, in the order they are written. */
internal val PLAYER_KEYS = listOf("id", "name", "active", "startingMu", "createdAt")

/** A version-1 game's keys, in the order they are written. */
internal val GAME_KEYS = listOf("id", "playedAt", "createdAt", "selection", "source", "winner", "score", "bibs", "nonBibs")

/** A score's keys, and a side entry's keys. */
internal val SCORE_KEYS = listOf("bibs", "nonBibs")
internal val SIDE_ENTRY_KEYS = listOf("player", "goals")

/** The file's words for who won; bibs are team A. */
internal fun Outcome.toFileCode(): String = when (this) {
    Outcome.A_WINS -> "bibs"
    Outcome.B_WINS -> "nonBibs"
    Outcome.DRAW -> "draw"
}

/** Thrown inside the validator only, to stop at the first problem. Never escapes it. */
private class Refused(val problem: BackupProblem) : Exception(null, null, false, false)

private fun refuse(problem: BackupProblem): Nothing = throw Refused(problem)

/** Checks [root] (already strictly parsed) against the rules, as of [now]. */
internal fun validateBackup(root: JsonElement, now: Instant): DecodeResult = try {
    BackupReader(now).read(root)
} catch (refused: Refused) {
    DecodeResult.Invalid(refused.problem)
}

private class BackupReader(private val now: Instant) {
    /**
     * The latest time the file may hold: a day past the later of when the file says it was
     * written and the reading phone's now. Measuring from the file's own `exportedAt` means
     * a file from a phone whose clock ran ahead still restores on a phone whose clock
     * doesn't, and the other way round. Set once `exportedAt` is read.
     */
    private var latestMs: Long = Long.MAX_VALUE

    fun read(root: JsonElement): DecodeResult {
        val top = root as? JsonObject ?: refuse(BackupProblem.NotABackup)
        val format = top["format"]
        if (format !is JsonPrimitive || !format.isString || format.content != BACKUP_FORMAT) {
            refuse(BackupProblem.NotABackup)
        }
        val version = (top["version"] as? JsonPrimitive)?.let(::versionOf) ?: refuse(BackupProblem.NotABackup)
        if (version > BACKUP_VERSION) refuse(BackupProblem.NewerVersion(version))
        // Only version 1 exists. A later reader upgrades older versions here, as it parses.
        return readVersion1(top)
    }

    /** A version number: a positive whole number (a huge one counts as Int.MAX_VALUE). */
    private fun versionOf(p: JsonPrimitive): Int? {
        if (p.isString) return null
        val text = p.content
        if (text.isEmpty() || text[0] !in '1'..'9' || !text.all { it in '0'..'9' }) return null
        return if (text.length > 9) Int.MAX_VALUE else text.toInt()
    }

    private fun readVersion1(top: JsonObject): DecodeResult {
        exactKeys(top, TOP_KEYS) { refuse(BackupProblem.BadField(it)) }
        val exportedAt = timeMs(top.getValue("exportedAt")) ?: refuse(BackupProblem.BadField("exportedAt"))
        latestMs = maxOf(exportedAt, now.toEpochMilli()) + FUTURE_SLACK_MS
        stringOf(top.getValue("exportedBy")) ?: refuse(BackupProblem.BadField("exportedBy"))
        val playerItems = top.getValue("players") as? JsonArray ?: refuse(BackupProblem.BadField("players"))
        val gameItems = top.getValue("games") as? JsonArray ?: refuse(BackupProblem.BadField("games"))
        if (playerItems.size > MAX_BACKUP_PLAYERS) refuse(BackupProblem.BadField("players"))
        if (gameItems.size > MAX_BACKUP_GAMES) refuse(BackupProblem.BadField("games"))
        if (playerItems.isEmpty()) refuse(BackupProblem.NoPlayers)

        val players = LinkedHashMap<String, StoredPlayer>()
        val namesTaken = HashSet<String>()
        playerItems.forEachIndexed { i, item ->
            val player = player(i + 1, item)
            if (players.put(player.id, player) != null) refuse(BackupProblem.DuplicateId(player.id))
            // Kotlin's lowercase(), as the repository compares: "Émile" and "émile" clash.
            if (!namesTaken.add(player.name.lowercase())) refuse(BackupProblem.DuplicateName(player.name))
        }

        val gameIds = HashSet<String>()
        val games = gameItems.mapIndexed { i, item ->
            game(i + 1, item, players).also { if (!gameIds.add(it.id)) refuse(BackupProblem.DuplicateId(it.id)) }
        }

        val sortedGames = games.sortedWith(replayOrder)
        val snapshot = Snapshot(
            players = players.values.sortedWith(compareBy({ it.createdAt }, { it.id })),
            games = sortedGames,
        )
        val summary = BackupSummary(
            players = snapshot.players.size,
            games = sortedGames.size,
            firstPlayed = sortedGames.firstOrNull()?.let { Instant.ofEpochMilli(it.playedAt) },
            lastPlayed = sortedGames.maxOfOrNull { it.playedAt }?.let { Instant.ofEpochMilli(it) },
            exportedAt = Instant.ofEpochMilli(exportedAt),
            gamesWithoutScore = sortedGames.count { it.score == null },
        )
        return DecodeResult.Ok(snapshot, summary)
    }

    private fun player(index: Int, item: JsonElement): StoredPlayer {
        fun bad(field: String): Nothing = refuse(BackupProblem.BadPlayer(index, field))
        val obj = item as? JsonObject ?: bad("entry")
        exactKeys(obj, PLAYER_KEYS, ::bad)
        val id = idOf(obj.getValue("id")) ?: bad("id")
        val name = nameOf(obj.getValue("name")) ?: bad("name")
        val active = booleanOf(obj.getValue("active")) ?: bad("active")
        val mu = doubleOf(obj.getValue("startingMu"))
            ?.takeIf { it.isFinite() && it >= MIN_STARTING_MU && it <= MAX_STARTING_MU }
            ?: bad("startingMu")
        val createdAt = timeMs(obj.getValue("createdAt"))?.takeIf(::inRange) ?: bad("createdAt")
        return StoredPlayer(id = id, name = name, active = active, startingMu = mu, createdAt = createdAt)
    }

    private fun game(index: Int, item: JsonElement, players: Map<String, StoredPlayer>): FinalGame {
        val obj = item as? JsonObject
        // The date goes in every message about this game, if it can be read at all.
        val playedAt = obj?.get("playedAt")?.let(::timeMs)
        val shownDate = playedAt?.let { Instant.ofEpochMilli(it) }
        fun bad(reason: GameReason, field: String? = null, name: String? = null): Nothing =
            refuse(BackupProblem.BadGame(index, shownDate, reason, playerName = name, field = field))

        if (obj == null) bad(GameReason.BAD_FIELD, "entry")
        exactKeys(obj, GAME_KEYS) { bad(GameReason.BAD_FIELD, it) }
        val id = idOf(obj.getValue("id")) ?: bad(GameReason.BAD_FIELD, "id")
        val played = checkTime(playedAt, "playedAt", ::bad)
        val created = checkTime(timeMs(obj.getValue("createdAt")), "createdAt", ::bad)
        val selectionCode = stringOf(obj.getValue("selection"))
        val selection = Selection.entries.firstOrNull { it.toCode() == selectionCode } ?: bad(GameReason.BAD_SELECTION)
        val sourceCode = stringOf(obj.getValue("source"))
        val source = GameSource.entries.firstOrNull { it.toCode() == sourceCode } ?: bad(GameReason.BAD_FIELD, "source")
        val winnerCode = stringOf(obj.getValue("winner"))
        val outcome = Outcome.entries.firstOrNull { it.toFileCode() == winnerCode } ?: bad(GameReason.BAD_WINNER)
        val score = score(obj.getValue("score")) { bad(GameReason.BAD_SCORE) }
        // The app can't make one (with a score, the winner follows it), so a file that has one
        // was changed by hand or written by a faulty tool: refused, so History never shows a
        // result that contradicts itself.
        if (score != null && outcome != scoreSays(score)) bad(GameReason.SCORE_NOT_WINNER)

        val seen = HashSet<String>()
        fun side(key: String): List<PlayerGoals> {
            val entries = obj.getValue(key) as? JsonArray ?: bad(GameReason.BAD_FIELD, key)
            if (entries.isEmpty()) bad(GameReason.EMPTY_SIDE, key)
            if (entries.size > MAX_PLAYERS_PER_GAME) bad(GameReason.TOO_MANY_PLAYERS)
            return entries.map { entry ->
                val e = entry as? JsonObject ?: bad(GameReason.BAD_FIELD, key)
                exactKeys(e, SIDE_ENTRY_KEYS) { bad(GameReason.BAD_FIELD, key) }
                val playerElement = e.getValue("player")
                if (stringOf(playerElement) == null) bad(GameReason.BAD_FIELD, key)
                val playerId = idOf(playerElement) ?: bad(GameReason.UNKNOWN_PLAYER)
                val player = players[playerId] ?: bad(GameReason.UNKNOWN_PLAYER)
                if (!seen.add(playerId)) bad(GameReason.PLAYER_TWICE, name = player.name)
                val goals = wholeOf(e.getValue("goals"), MAX_GOALS) ?: bad(GameReason.BAD_GOALS, name = player.name)
                PlayerGoals(playerId, goals)
            }
        }
        val bibs = side("bibs")
        val nonBibs = side("nonBibs")
        if (bibs.size + nonBibs.size > MAX_PLAYERS_PER_GAME) bad(GameReason.TOO_MANY_PLAYERS)

        return FinalGame(
            id = id,
            playedAt = played,
            createdAt = created,
            selection = selection,
            source = source,
            outcome = outcome,
            score = score,
            teamA = bibs.sortedBy { it.playerId },
            teamB = nonBibs.sortedBy { it.playerId },
        )
    }

    private inline fun checkTime(ms: Long?, field: String, bad: (GameReason, String?, String?) -> Nothing): Long {
        val fieldName = field.takeIf { it != "playedAt" }
        if (ms == null) bad(GameReason.BAD_DATE, fieldName, null)
        if (ms > latestMs) bad(GameReason.FUTURE_DATE, fieldName, null)
        return ms
    }

    private inline fun score(element: JsonElement, bad: () -> Nothing): Score? {
        if (element is JsonNull) return null
        val obj = element as? JsonObject ?: bad()
        if (obj.keys != SCORE_KEYS.toSet()) bad()
        val a = wholeOf(obj.getValue("bibs"), MAX_GOALS) ?: bad()
        val b = wholeOf(obj.getValue("nonBibs"), MAX_GOALS) ?: bad()
        return Score(a, b)
    }

    private fun inRange(ms: Long): Boolean = ms <= latestMs

    private fun scoreSays(score: Score): Outcome = when {
        score.a > score.b -> Outcome.A_WINS
        score.b > score.a -> Outcome.B_WINS
        else -> Outcome.DRAW
    }
}

/** Refuses the first unknown key, then the first missing one, through [bad]. */
private inline fun exactKeys(obj: JsonObject, keys: List<String>, bad: (String) -> Nothing) {
    for (key in obj.keys) if (key !in keys) bad(key)
    for (key in keys) if (key !in obj) bad(key)
}

private fun stringOf(element: JsonElement): String? =
    (element as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun booleanOf(element: JsonElement): Boolean? {
    val p = element as? JsonPrimitive ?: return null
    if (p.isString || p is JsonNull) return null
    return when (p.content) {
        "true" -> true
        "false" -> false
        else -> null
    }
}

/**
 * A whole number from 0 to [max], written plainly: `3`, not `3.0`, `3e0`, `"3"` or `-0`.
 * Checked digit by digit, so a number a million digits long costs nothing.
 */
private fun wholeOf(element: JsonElement, max: Int): Int? {
    val p = element as? JsonPrimitive ?: return null
    if (p.isString || p is JsonNull) return null
    val text = p.content
    if (text.isEmpty() || text.length > 9 || !text.all { it in '0'..'9' }) return null
    if (text.length > 1 && text[0] == '0') return null
    return text.toInt().takeIf { it <= max }
}

/** Any JSON number, as the nearest double (the strict check has already vetted its grammar). */
private fun doubleOf(element: JsonElement): Double? {
    val p = element as? JsonPrimitive ?: return null
    if (p.isString || p is JsonNull) return null
    val text = p.content
    if (text.isEmpty() || (text[0] != '-' && text[0] !in '0'..'9')) return null // not true/false
    return try {
        java.lang.Double.parseDouble(text)
    } catch (_: NumberFormatException) {
        null
    }
}

/** An id: 1 to [MAX_ID_LENGTH] of `A-Z a-z 0-9 _ -`. */
private fun idOf(element: JsonElement): String? {
    val text = stringOf(element) ?: return null
    if (text.isEmpty() || text.length > MAX_ID_LENGTH) return null
    return text.takeIf { id -> id.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' } }
}

/**
 * A player's name, tidied exactly as the repository tidies it ([normaliseName]): not blank,
 * at most [MAX_NAME_LENGTH] characters (UTF-16 units, as Kotlin counts), and free of
 * control characters (a name is shown on screen; a tab or newline was already turned into
 * a space by tidying).
 */
private fun nameOf(element: JsonElement): String? {
    val raw = stringOf(element) ?: return null
    val name = normaliseName(raw)
    if (name.isEmpty() || name.length > MAX_NAME_LENGTH) return null
    if (name.any { Character.isISOControl(it) }) return null
    return name
}

private val timeShape = Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?(Z|[+-]\d{2}:\d{2})""")

/**
 * An ISO-8601 time with an offset (`Z` or `±hh:mm`), seconds required, fractional seconds
 * optional (0 to 9 digits; anything past the millisecond is dropped), as epoch ms.
 */
private fun timeMs(element: JsonElement): Long? {
    val text = stringOf(element) ?: return null
    if (text.length > 40 || !timeShape.matches(text)) return null
    return try {
        OffsetDateTime.parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toEpochMilli()
    } catch (_: DateTimeException) {
        null
    } catch (_: ArithmeticException) {
        null
    }
}
