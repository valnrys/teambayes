package io.github.valnrys.teambayes.data.backup

import io.github.valnrys.teambayes.data.FinalGame
import io.github.valnrys.teambayes.data.GameSource
import io.github.valnrys.teambayes.data.PlayerGoals
import io.github.valnrys.teambayes.data.Score
import io.github.valnrys.teambayes.data.Selection
import io.github.valnrys.teambayes.data.Snapshot
import io.github.valnrys.teambayes.data.StoredPlayer
import io.github.valnrys.teambayes.engine.Outcome
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.fail

/** The clock every backup test reads as "now". */
internal val NOW: Instant = Instant.parse("2027-01-01T18:30:05.120Z")
internal val LONDON: ZoneId = ZoneId.of("Europe/London")

internal fun ms(iso: String): Long = Instant.parse(iso).toEpochMilli()

internal fun stored(id: String, name: String, mu: Double = 25.0, active: Boolean = true, createdAt: String = "2026-11-17T19:02:41.007Z") =
    StoredPlayer(id = id, name = name, active = active, startingMu = mu, createdAt = ms(createdAt))

/** A small valid snapshot, in the codec's canonical order. */
internal val SAMPLE = Snapshot(
    players = listOf(
        stored("p-bramwell", "Bramwell"),
        stored("p-ottoline", "Ottoline", mu = 33.333333333333336),
        stored("p-perpetua", "Perpetua", mu = 16.666666666666668, active = false),
    ),
    games = listOf(
        FinalGame(
            id = "g-0001",
            playedAt = ms("2026-05-14T11:00:00Z"),
            createdAt = ms("2026-07-22T14:03:24.665Z"),
            selection = Selection.UNKNOWN,
            source = GameSource.IMPORT,
            outcome = Outcome.A_WINS,
            score = null,
            teamA = listOf(PlayerGoals("p-ottoline", 0), PlayerGoals("p-perpetua", 0)),
            teamB = listOf(PlayerGoals("p-bramwell", 0)),
        ),
        FinalGame(
            id = "g-0002",
            playedAt = ms("2026-12-09T12:00:00Z"),
            createdAt = ms("2026-12-09T21:40:12.301Z"),
            selection = Selection.GENERATED,
            source = GameSource.APP,
            outcome = Outcome.DRAW,
            score = Score(3, 3),
            teamA = listOf(PlayerGoals("p-bramwell", 3)),
            teamB = listOf(PlayerGoals("p-ottoline", 3)),
        ),
    ),
)

internal fun encodeSample(snapshot: Snapshot = SAMPLE): String =
    BackupCodec.encode(snapshot, NOW, LONDON, "TeamBayes test")

internal fun decode(text: String): DecodeResult = BackupCodec.decode(text, NOW)

internal fun assertProblem(expected: BackupProblem, text: String) {
    when (val result = decode(text)) {
        is DecodeResult.Invalid -> assertEquals(expected, result.problem)
        is DecodeResult.Ok -> fail("Expected $expected, but the file was accepted")
    }
}

internal fun assertOk(text: String): DecodeResult.Ok = when (val result = decode(text)) {
    is DecodeResult.Ok -> result
    is DecodeResult.Invalid -> throw AssertionError("Expected a valid file, got ${result.problem}")
}

// ---- Editing a file as a plain tree, so each test changes just one thing.

/** Written into the file exactly as given, for number and literal edge cases. */
internal data class Raw(val text: String)

internal typealias Tree = MutableMap<String, Any?>

internal fun treeOf(text: String): Tree {
    @Suppress("UNCHECKED_CAST")
    return plain(Json.parseToJsonElement(text)) as Tree
}

private fun plain(element: JsonElement): Any? = when (element) {
    is JsonObject -> element.mapValuesTo(LinkedHashMap()) { plain(it.value) }
    is JsonArray -> element.mapTo(ArrayList()) { plain(it) }
    is JsonNull -> null
    is JsonPrimitive -> if (element.isString) element.content else Raw(element.content)
}

internal fun render(value: Any?): String = when (value) {
    null -> "null"
    is Raw -> value.text
    is String -> JsonPrimitive(value).toString()
    is Boolean, is Number -> value.toString()
    is Map<*, *> -> value.entries.joinToString(",", "{", "}") { (k, v) -> JsonPrimitive(k as String).toString() + ":" + render(v) }
    is List<*> -> value.joinToString(",", "[", "]") { render(it) }
    else -> error("Can't render $value")
}

/** The sample file with [change] applied to its tree. */
internal fun sampleWith(change: Tree.() -> Unit): String = render(treeOf(encodeSample()).apply(change))

@Suppress("UNCHECKED_CAST")
internal fun Tree.list(key: String): MutableList<Any?> = this[key] as MutableList<Any?>

@Suppress("UNCHECKED_CAST")
internal fun Tree.player(index: Int): Tree = list("players")[index] as Tree

@Suppress("UNCHECKED_CAST")
internal fun Tree.game(index: Int): Tree = list("games")[index] as Tree

@Suppress("UNCHECKED_CAST")
internal fun Tree.entry(side: String, index: Int): Tree = list(side)[index] as Tree

@Suppress("UNCHECKED_CAST")
internal fun Tree.obj(key: String): Tree = this[key] as Tree
