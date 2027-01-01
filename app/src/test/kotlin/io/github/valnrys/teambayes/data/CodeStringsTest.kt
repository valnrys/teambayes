package io.github.valnrys.teambayes.data

import io.github.valnrys.teambayes.AppScreen
import io.github.valnrys.teambayes.appScreenFromSavedText
import io.github.valnrys.teambayes.data.backup.toFileCode
import io.github.valnrys.teambayes.toSavedText
import io.github.valnrys.teambayes.engine.Outcome
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the exact text written to the database and to backup files for every enum
 * constant. Rows and files already out there hold these strings, so changing one (for
 * instance by renaming a constant) would silently break them. If a test here fails,
 * fix the code, not the test: a real format change needs a migration and a file version.
 */
class CodeStringsTest {

    @Test
    fun `selection codes are pinned and round-trip`() {
        assertEquals(
            mapOf(
                Selection.GENERATED to "generated",
                Selection.EDITED to "edited",
                Selection.MANUAL to "manual",
                Selection.UNKNOWN to "unknown",
            ),
            Selection.entries.associateWith { it.toCode() },
        )
        for (s in Selection.entries) assertEquals(s, selectionFromCode(s.toCode()))
    }

    @Test
    fun `source codes are pinned and round-trip`() {
        assertEquals(
            mapOf(GameSource.APP to "app", GameSource.IMPORT to "import"),
            GameSource.entries.associateWith { it.toCode() },
        )
        for (s in GameSource.entries) assertEquals(s, sourceFromCode(s.toCode()))
    }

    @Test
    fun `team codes are pinned`() {
        assertEquals(mapOf(Team.A to "a", Team.B to "b"), Team.entries.associateWith { it.toCode() })
    }

    @Test
    fun `winner codes are pinned in the database and in the file`() {
        assertEquals(
            mapOf(Outcome.A_WINS to "a", Outcome.B_WINS to "b", Outcome.DRAW to "draw"),
            Outcome.entries.associateWith { it.toCode() },
        )
        for (o in Outcome.entries) assertEquals(o, outcomeFromCode(o.toCode()))
        assertEquals(
            mapOf(Outcome.A_WINS to "bibs", Outcome.B_WINS to "nonBibs", Outcome.DRAW to "draw"),
            Outcome.entries.associateWith { it.toFileCode() },
        )
    }

    @Test
    fun `game status codes are pinned`() {
        assertEquals("pending", GameStatus.PENDING)
        assertEquals("final", GameStatus.FINAL)
    }

    @Test
    fun `the saved screen is text and round-trips`() {
        assertEquals(mapOf(AppScreen.FIRST_RUN to "FIRST_RUN", AppScreen.MAIN to "MAIN"), AppScreen.entries.associateWith { it.toSavedText() })
        for (screen in AppScreen.entries) assertEquals(screen, appScreenFromSavedText(screen.toSavedText()))
        assertEquals("", null.toSavedText())
        assertEquals(null, appScreenFromSavedText(""))
        assertEquals(null, appScreenFromSavedText("GONE"))
    }
}
