package io.github.valnrys.teambayes.data.backup

import io.github.valnrys.teambayes.data.FinalGame
import io.github.valnrys.teambayes.data.PlayerGoals
import io.github.valnrys.teambayes.data.Snapshot
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.data.replayOrder
import io.github.valnrys.teambayes.data.toCode
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Writes and reads backup files (format [BACKUP_FORMAT], version [BACKUP_VERSION]).
 * Pure Kotlin: no Android, no files, no clock of its own.
 */
object BackupCodec {

    /**
     * [snapshot] as a backup file's text. The same data always gives the same text, apart
     * from [exportedAt] and [exportedBy]: players sorted by creation time then id, games in
     * replay order, each side's players by id; keys in a fixed order, two-space indent, one
     * key per line, non-ASCII written as is, LF line ends and a final newline.
     *
     * Every time (including `playedAt`) is written in UTC with exactly three millisecond
     * digits and `Z`. So [zone] is not used by version 1; it stays in the signature for a
     * later version that may want local dates.
     *
     * The snapshot is written as given; [decode] is what checks the rules. To save a file
     * the phone can be sure of restoring, use [export], which checks it too.
     *
     * @throws IllegalArgumentException if a player's starting mu isn't finite (JSON has no
     *   way to write it). The repository never stores one.
     */
    fun encode(snapshot: Snapshot, exportedAt: Instant, @Suppress("UNUSED_PARAMETER") zone: ZoneId, exportedBy: String): String {
        val root = buildJsonObject {
            put("format", BACKUP_FORMAT)
            put("version", BACKUP_VERSION)
            put("exportedAt", utcMillis(exportedAt.toEpochMilli()))
            put("exportedBy", exportedBy)
            putJsonArray("players") {
                snapshot.players.sortedWith(compareBy<StoredPlayer>({ it.createdAt }, { it.id })).forEach { add(it.toJson()) }
            }
            putJsonArray("games") {
                snapshot.games.sortedWith(replayOrder).forEach { add(it.toJson()) }
            }
        }
        return StringBuilder().apply { write(root, 0) }.append('\n').toString()
    }

    /**
     * [snapshot] as a backup file's bytes, read back through [decodeBytes] first, so a file
     * is only ever handed over if this app will restore it. If it wouldn't, nothing is
     * handed over and [ExportResult.Refused] says why, in the words a restore would use.
     *
     * **Dates never stop the app's own export.** The file is stamped with the later of
     * [exportedAt] (the phone's clock) and the latest time in [snapshot]. So a phone whose
     * clock was put back after a game was saved, or that restored a file from a phone whose
     * clock ran fast, still makes a file it (and any phone) will restore: the reader allows
     * times up to a day past the file's own `exportedAt`.
     *
     * The repository can still hold things a backup can't: a name over 60 characters or
     * with a control character (no screen can type one, but the repository doesn't refuse
     * it), a player with more than 99 goals, or more players or games than a file allows.
     * These are refused here rather than written into a file that won't restore, as is a
     * starting skill that isn't a finite number (only a corrupt row could hold one). Never
     * throws for the data it's given.
     */
    /**
     * A short, fixed summary of [snapshot]'s data: the SHA-256 of its backup file written
     * with no date or app name, as hex. The file lists players, games and each side in a
     * fixed order, so the same players and games always give the same fingerprint, however
     * they were read; any changed field gives a different one. `null` if it can't be written
     * (a value no backup can hold). Used to prove where an interrupted restore or undo got to.
     */
    fun fingerprint(snapshot: Snapshot): String? = try {
        val text = encode(snapshot, Instant.EPOCH, ZoneOffset.UTC, "")
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    } catch (_: IllegalArgumentException) {
        null
    }

    fun export(snapshot: Snapshot, exportedAt: Instant, zone: ZoneId, exportedBy: String): ExportResult {
        // A number JSON can't hold (a corrupt row) is refused like any other bad value,
        // numbered as the file would list the players, rather than thrown.
        snapshot.players.sortedWith(compareBy<StoredPlayer>({ it.createdAt }, { it.id }))
            .indexOfFirst { !it.startingMu.isFinite() }
            .takeIf { it >= 0 }
            ?.let { return ExportResult.Refused(BackupProblem.BadPlayer(it + 1, "startingMu")) }
        val stamp = maxOf(exportedAt, latestTime(snapshot))
        val bytes = encode(snapshot, stamp, zone, exportedBy).toByteArray(Charsets.UTF_8)
        return when (val check = decodeBytes(bytes, stamp)) {
            is DecodeResult.Ok -> ExportResult.Ready(bytes, check.summary)
            is DecodeResult.Invalid -> ExportResult.Refused(check.problem)
        }
    }

    /** The latest time anywhere in [snapshot], or the start of 1970 if it has none. */
    private fun latestTime(snapshot: Snapshot): Instant {
        var latest = 0L
        snapshot.players.forEach { latest = maxOf(latest, it.createdAt) }
        snapshot.games.forEach { latest = maxOf(latest, it.playedAt, it.createdAt) }
        return Instant.ofEpochMilli(latest)
    }

    /**
     * Reads a backup file's [text], checking all of it, as of [now] (for the "not in the
     * future" rule, which allows a day past the later of [now] and the file's `exportedAt`). Never throws: anything wrong gives [DecodeResult.Invalid] with the
     * first problem found. A valid file gives a [Snapshot] with names tidied as the
     * repository tidies them, players sorted by creation time then id, games in replay
     * order and each side by player id (the order the repository reads them in).
     *
     * Reads every version up to [BACKUP_VERSION]; a newer one is refused with
     * [BackupProblem.NewerVersion]. One leading byte order mark is allowed.
     */
    fun decode(text: String, now: Instant): DecodeResult {
        if (text.length > MAX_BACKUP_BYTES || utf8Length(text) > MAX_BACKUP_BYTES) {
            return DecodeResult.Invalid(BackupProblem.TooBig)
        }
        val body = text.removePrefix("\uFEFF")
        if (!isStrictJson(body)) return DecodeResult.Invalid(BackupProblem.NotJson)
        val root = try {
            Json.parseToJsonElement(body)
        } catch (_: Exception) {
            // The strict check should have caught anything the library refuses; be safe.
            return DecodeResult.Invalid(BackupProblem.NotJson)
        }
        return validateBackup(root, now)
    }

    /**
     * Reads a backup file's raw [bytes] (as [readLimited] returns them): more than
     * [MAX_BACKUP_BYTES] is [BackupProblem.TooBig], text that isn't strict UTF-8 is
     * [BackupProblem.NotJson], and the rest is as [decode]. Never throws.
     */
    fun decodeBytes(bytes: ByteArray, now: Instant): DecodeResult {
        if (bytes.size > MAX_BACKUP_BYTES) return DecodeResult.Invalid(BackupProblem.TooBig)
        val text = strictUtf8(bytes) ?: return DecodeResult.Invalid(BackupProblem.NotJson)
        return decode(text, now)
    }
}

private fun StoredPlayer.toJson(): JsonObject {
    require(startingMu.isFinite()) { "Player $id has a starting mu of $startingMu, which a backup can't hold" }
    return buildJsonObject {
        put("id", id)
        put("name", name)
        put("active", active)
        // Kotlin's Double.toString: digits that read back to the same bits, always with a
        // decimal point or exponent ("25.0", never "25").
        put("startingMu", startingMu)
        put("createdAt", utcMillis(createdAt))
    }
}

private fun FinalGame.toJson(): JsonObject = buildJsonObject {
    put("id", id)
    put("playedAt", utcMillis(playedAt))
    put("createdAt", utcMillis(createdAt))
    put("selection", selection.toCode())
    put("source", source.toCode())
    put("winner", outcome.toFileCode())
    val score = score
    if (score == null) {
        put("score", JsonNull)
    } else {
        putJsonObject("score") {
            put("bibs", score.a)
            put("nonBibs", score.b)
        }
    }
    put("bibs", side(teamA))
    put("nonBibs", side(teamB))
}

private fun side(players: List<PlayerGoals>): JsonArray = buildJsonArray {
    players.sortedBy { it.playerId }.forEach { (playerId, goals) ->
        addJsonObject {
            put("player", playerId)
            put("goals", goals)
        }
    }
}

private val utcFormat: DateTimeFormatter =
    DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)

/** Epoch [ms] as `2026-07-22T14:03:24.665Z`. */
internal fun utcMillis(ms: Long): String = utcFormat.format(Instant.ofEpochMilli(ms))

// The printer. Written here rather than using the library's pretty-printer so the layout
// is fixed exactly (and matches the web-import converter's Python json.dumps(indent=2,
// ensure_ascii=False)): every object and array expanded, empty ones as {} and [].

private fun StringBuilder.write(element: JsonElement, indent: Int) {
    when (element) {
        is JsonObject -> if (element.isEmpty()) {
            append("{}")
        } else {
            append("{\n")
            var first = true
            for ((key, value) in element) {
                if (!first) append(",\n")
                first = false
                pad(indent + 1)
                quoted(key)
                append(": ")
                write(value, indent + 1)
            }
            append('\n')
            pad(indent)
            append('}')
        }
        is JsonArray -> if (element.isEmpty()) {
            append("[]")
        } else {
            append("[\n")
            element.forEachIndexed { i, value ->
                if (i > 0) append(",\n")
                pad(indent + 1)
                write(value, indent + 1)
            }
            append('\n')
            pad(indent)
            append(']')
        }
        is JsonPrimitive -> if (element.isString) quoted(element.content) else append(element.content)
    }
}

private fun StringBuilder.pad(level: Int) {
    repeat(level) { append("  ") }
}

/**
 * [text] as a JSON string, escaped as Python's json.dumps does with ensure_ascii off:
 * quote, backslash and control characters only (`\n` style where there is one, otherwise
 * `\u00xx` in lower case). A lone surrogate is escaped too, so the text stays valid UTF-8.
 */
private fun StringBuilder.quoted(text: String) {
    append('"')
    for ((i, c) in text.withIndex()) {
        when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c == '\b' -> append("\\b")
            c == '\u000C' -> append("\\f")
            c.code < 0x20 || isLoneSurrogate(text, i) -> append("\\u").append(String.format(Locale.ROOT, "%04x", c.code))
            else -> append(c)
        }
    }
    append('"')
}

private fun isLoneSurrogate(text: String, i: Int): Boolean {
    val c = text[i]
    return when {
        Character.isHighSurrogate(c) -> i + 1 >= text.length || !Character.isLowSurrogate(text[i + 1])
        Character.isLowSurrogate(c) -> i == 0 || !Character.isHighSurrogate(text[i - 1])
        else -> false
    }
}
