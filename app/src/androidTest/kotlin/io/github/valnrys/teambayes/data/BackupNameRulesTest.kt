package io.github.valnrys.teambayes.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.valnrys.teambayes.data.backup.BackupCodec
import io.github.valnrys.teambayes.data.backup.BackupProblem
import io.github.valnrys.teambayes.data.backup.DecodeResult
import java.time.Instant
import java.time.ZoneOffset
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Two rules say when two names are "the same": the database's unique index on names
 * (SQLite's NOCASE, which folds A-Z only) and the backup reader's (the repository's:
 * tidied by [normaliseName], then compared with Kotlin's `lowercase()`). A file the reader
 * accepts must never be refused by the database, or a restore would fail half-way through
 * its checks. These run on the real SQLite, which the laptop tests can't.
 */
@RunWith(AndroidJUnit4::class)
class BackupNameRulesTest : DatabaseTest() {

    private val now = Instant.parse("2027-01-01T12:00:00Z")

    /** [names] as written in a backup file, exactly as given (the reader tidies them). */
    private fun fileWith(names: List<String>): String = BackupCodec.encode(
        Snapshot(
            players = names.mapIndexed { i, name -> StoredPlayer("p$i", name, active = true, startingMu = 25.0, createdAt = now.toEpochMilli() - i) },
            games = emptyList(),
        ),
        now, ZoneOffset.UTC, "TeamBayes name test",
    )

    /** Decodes [names]; if the reader accepts them, the database must take them. Returns whether it accepted. */
    private suspend fun readerAcceptsAndDatabaseAgrees(names: List<String>, refusedAsDuplicate: Boolean = true): Boolean =
        when (val decoded = BackupCodec.decode(fileWith(names), now)) {
            is DecodeResult.Invalid -> {
                if (refusedAsDuplicate) assertTrue("$names: ${decoded.problem}", decoded.problem is BackupProblem.DuplicateName)
                false
            }
            is DecodeResult.Ok -> {
                try {
                    backup.replaceAll(decoded.snapshot)
                } catch (e: Exception) {
                    fail("The reader accepted $names but the database refused them: $e")
                }
                assertEquals(decoded.snapshot.players.map { it.name }.toSet(), backup.snapshot().players.map { it.name }.toSet())
                true
            }
        }

    @Test
    fun pairsThatDifferOnlyByCaseSpacesOrUnicodeForm_areOneName_andTheRestAreTwo() = runTest {
        val sameName = listOf(
            "OTTOLINE" to "ottoline", // A-Z case: both rules agree
            "Émile" to "émile", // case outside A-Z: NOCASE would let both in; the reader doesn't
            "Zoë" to "ZOË",
            "Σίσυφος" to "ΣΊΣΥΦΟΣ", // Greek, with a final sigma
            "ǅemal" to "ǆemal", // a title-case letter
            "Kelvin\u212A" to "Kelvink", // the Kelvin sign lower-cases to k
            "Émile" to "E\u0301mile", // the same letter, composed and decomposed
            "Ottoline" to "  Ottoline ", // spaces around
            "Van der Berg" to "Van  der\u00a0Berg", // spaces inside, one of them non-breaking
            "Bramwell" to "Bramwell\t",
        )
        for ((a, b) in sameName) {
            assertEquals("'$a' and '$b' are one name", false, readerAcceptsAndDatabaseAgrees(listOf(a, b)))
        }
        val twoNames = listOf(
            "ß" to "SS", // lower-cases to itself; "SS" to "ss"
            "İlkay" to "ilkay", // dotted capital I lower-cases to i and a combining dot
            "Ilkay" to "ılkay", // dotless i
            "Ottoline" to "Ottolina",
            "Émile" to "Emile",
        )
        for ((a, b) in twoNames) {
            assertEquals("'$a' and '$b' are two names", true, readerAcceptsAndDatabaseAgrees(listOf(a, b)))
        }
    }

    @Test
    fun theReaderAndTheRepositoryAgreeOnEveryPair() = runTest {
        val pairs = listOf(
            "OTTOLINE" to "ottoline", "Émile" to "émile", "Émile" to "E\u0301mile", "Ottoline" to " Ottoline",
            "Van der Berg" to "Van  der Berg", "ß" to "SS", "İlkay" to "ilkay", "Ilkay" to "ılkay", "Σίσυφος" to "ΣΊΣΥΦΟΣ",
        )
        for ((a, b) in pairs) {
            val readerAccepts = BackupCodec.decode(fileWith(listOf(a, b)), now) is DecodeResult.Ok
            backup.replaceAll(Snapshot(emptyList(), emptyList()))
            players.addPlayer(a, 25.0)
            val repositoryAccepts = try {
                players.addPlayer(b, 25.0)
                true
            } catch (_: DuplicateNameException) {
                false
            }
            assertEquals("'$a' then '$b'", repositoryAccepts, readerAccepts)
        }
    }

    @Test
    fun randomNameListsTheReaderAccepts_alwaysGoIntoTheDatabase() = runTest {
        val pieces = listOf(
            "ottoline", "BRAMWELL", "Zoë", "E\u0301mile", "émile", "ß", "SS", "İ", "ı", "I", "i", "Σ", "σ", "ς",
            "ǅ", "ǆ", "Ǆ", "\u212A", "k", "K", " ", "  ", "\u00a0", "\t", "ﬀ", "FF", "ǰ", "J\u030C",
        )
        var accepted = 0
        repeat(300) { seed ->
            val random = Random(seed)
            val names = List(random.nextInt(2, 8)) { List(random.nextInt(1, 4)) { pieces.random(random) }.joinToString("") }
            // Some are refused for a blank name rather than a repeated one.
            if (readerAcceptsAndDatabaseAgrees(names, refusedAsDuplicate = false)) accepted++
        }
        assertTrue("accepted $accepted", accepted > 30)
        // The last restore is still intact.
        assertTrue(players.players.first().isNotEmpty())
    }
}
