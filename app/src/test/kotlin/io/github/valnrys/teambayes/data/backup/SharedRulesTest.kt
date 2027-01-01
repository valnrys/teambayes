package io.github.valnrys.teambayes.data.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The phone's side of `backup/shared-rules.json`: inputs the laptop converter
 * (`tools/webimport/convert.py`) and this reader must treat alike. The converter's
 * `SharedRulesTest` reads the same table (a Python test keeps the copies identical), so a
 * rule changed on one side and not the other fails a test.
 */
class SharedRulesTest {

    private val rules: JsonObject = Json.parseToJsonElement(
        requireNotNull(javaClass.getResource("/backup/shared-rules.json")) { "missing shared-rules.json" }.readText(),
    ).jsonObject

    private fun strings(key: String) = rules.getValue(key).jsonArray.map { it.jsonPrimitive.content }
    private fun numbers(key: String) = rules.getValue(key).jsonArray.map { it.jsonPrimitive.content }
    private fun pairs(key: String) = rules.getValue(key).jsonArray.map { pair ->
        pair.jsonArray.map { it.jsonPrimitive.content }.let { it[0] to it[1] }
    }

    private fun refused(text: String): Boolean = decode(text) is DecodeResult.Invalid

    /** The sample file with the names under test in its first two players; the third's can't clash. */
    private fun withNames(first: String, second: String = "Sample two") =
        sampleWith { player(0)["name"] = first; player(1)["name"] = second; player(2)["name"] = "Sample three" }

    @Test
    fun `bad names are refused and good ones read`() {
        for (name in strings("badNames")) {
            assertTrue("should refuse ${name.escaped()}", refused(withNames(name)))
        }
        for (name in strings("goodNames")) {
            assertOk(withNames(name))
        }
    }

    @Test
    fun `duplicate names are refused under the repository's rule, and distinct ones read`() {
        for ((first, second) in pairs("duplicateNamePairs")) {
            val result = decode(withNames(first, second))
            assertTrue("should refuse ${first.escaped()} with ${second.escaped()}: $result", (result as? DecodeResult.Invalid)?.problem is BackupProblem.DuplicateName)
        }
        for ((first, second) in pairs("distinctNamePairs")) {
            assertOk(withNames(first, second))
        }
    }

    @Test
    fun `ids`() {
        for (id in strings("badIds")) {
            assertTrue("player id ${id.escaped()}", refused(sampleWith { player(0)["id"] = id }))
            assertTrue("game id ${id.escaped()}", refused(sampleWith { game(0)["id"] = id }))
        }
        for (id in strings("goodIds")) {
            assertOk(sampleWith { game(0)["id"] = id })
        }
    }

    @Test
    fun `goals, scores and starting values`() {
        for (n in numbers("badGoals")) {
            val result = decode(sampleWith { game(1).entry("bibs", 0)["goals"] = Raw(n) })
            assertEquals(GameReason.BAD_GOALS, ((result as DecodeResult.Invalid).problem as BackupProblem.BadGame).reason)
        }
        for (n in numbers("badScores")) {
            val result = decode(sampleWith { game(1).obj("score")["bibs"] = Raw(n) })
            assertEquals(GameReason.BAD_SCORE, ((result as DecodeResult.Invalid).problem as BackupProblem.BadGame).reason)
        }
        for (n in numbers("badStartingMu")) {
            assertEquals(DecodeResult.Invalid(BackupProblem.BadPlayer(1, "startingMu")), decode(sampleWith { player(0)["startingMu"] = Raw(n) }))
        }
    }

    @Test
    fun `a score and winner that disagree are refused, and ones that agree read`() {
        fun case(entry: kotlinx.serialization.json.JsonElement) = entry.jsonObject.let { o ->
            Triple(o.getValue("winner").jsonPrimitive.content, o.getValue("bibs").jsonPrimitive.content, o.getValue("nonBibs").jsonPrimitive.content)
        }
        for ((winner, bibs, nonBibs) in rules.getValue("scoreContradictsWinner").jsonArray.map(::case)) {
            val result = decode(sampleWith { game(1)["winner"] = winner; game(1)["score"] = Raw("{\"bibs\": $bibs, \"nonBibs\": $nonBibs}") })
            assertEquals("$winner $bibs-$nonBibs", GameReason.SCORE_NOT_WINNER, ((result as DecodeResult.Invalid).problem as BackupProblem.BadGame).reason)
        }
        for ((winner, bibs, nonBibs) in rules.getValue("scoreMatchesWinner").jsonArray.map(::case)) {
            assertOk(sampleWith { game(1)["winner"] = winner; game(1)["score"] = Raw("{\"bibs\": $bibs, \"nonBibs\": $nonBibs}") })
        }
    }

    private fun String.escaped() = map { if (it.code in 32..126) "$it" else "\\u%04x".format(it.code) }.joinToString("")
}
