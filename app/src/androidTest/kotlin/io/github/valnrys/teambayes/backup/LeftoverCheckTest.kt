package io.github.valnrys.teambayes.backup

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.valnrys.teambayes.AppContainer
import io.github.valnrys.teambayes.data.Snapshot
import io.github.valnrys.teambayes.data.backup.BackupCodec
import io.github.valnrys.teambayes.data.backup.ExportResult
import io.github.valnrys.teambayes.data.db.TeamBayesDatabase
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The leftover check as the app runs it when it starts, through the real [AppContainer],
 * real Room and real files: the copy and its note are written, the process "dies" (a new
 * [SafetyCopy] and container over the same folder and database), and the check works out
 * what's left.
 */
@RunWith(AndroidJUnit4::class)
class LeftoverCheckTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dir = File(context.cacheDir, "leftover-check-test/copy")
    private val note = File(dir.parentFile, "copy-copy-note")
    private lateinit var database: TeamBayesDatabase

    @Before fun open() {
        dir.parentFile!!.deleteRecursively()
        database = Room.inMemoryDatabaseBuilder(context, TeamBayesDatabase::class.java)
            .setDriver(BundledSQLiteDriver())
            .build()
    }

    @After fun close() {
        database.close()
        dir.parentFile!!.deleteRecursively()
    }

    /** A container as a freshly started process makes it: a new copy object over the same files. */
    private fun started() = AppContainer(database, SafetyCopy(dir))

    private fun exported(snapshot: Snapshot) =
        String((BackupCodec.export(snapshot, Instant.now(), ZoneId.systemDefault(), "TeamBayes test") as ExportResult.Ready).bytes)

    /** The phone's data now, and a different set to stand for what a copy holds. */
    private suspend fun phoneAndOther(): Pair<Snapshot, Snapshot> {
        val app = started()
        app.playerRepository.addPlayersInOrder(listOf("Ottoline", "Bramwell", "Zephyra"))
        val restored = app.backupRepository.snapshot()
        val before = restored.copy(players = restored.players.take(2).map { it.copy(name = it.name + " Senior") })
        return restored to before
    }

    private suspend fun status() = withContext(Dispatchers.IO) { SafetyCopy(dir).status() }

    @Test
    fun atStart_aCopyThatChangedNothing_isForgotten() = runBlocking {
        val (phone, _) = phoneAndOther()
        // Android closed the app after the copy was written, before the restore replaced anything.
        SafetyCopy(dir).save(exported(phone), restoring = BackupCodec.fingerprint(phone))
        assertTrue(note.isFile)

        // The job holds the copy's lock for the whole check: once it's done, so is every file change.
        withTimeout(10_000) { started().forgetLeftoverSafetyCopySoon().join() }
        assertFalse(status().kept)
        assertFalse(note.exists())
    }

    @Test
    fun atStart_anUndoStoppedBeforeItCommitted_isAnUndoAgain() = runBlocking {
        val (phone, before) = phoneAndOther()
        val copy = SafetyCopy(dir)
        copy.save(exported(before))
        copy.markUndo()
        // The undo wrote its note, then the process died inside the replace (which rolled back).
        copy.markUndoing(BackupCodec.fingerprint(phone))
        assertEquals("undoing:" + BackupCodec.fingerprint(phone), note.readText())
        assertEquals(SafetyCopy.Kind.UNSURE, status().kind)

        withTimeout(10_000) { started().forgetLeftoverSafetyCopySoon().join() }
        assertEquals(SafetyCopy.Kind.UNDO, status().kind)
        assertTrue(status().kept)
        assertFalse(note.exists())
    }

    @Test
    fun atStart_aRestoreThatCommitted_beforeItsNoteWasCleared_isAnUndo() = runBlocking {
        val (phone, before) = phoneAndOther()
        SafetyCopy(dir).save(exported(before), restoring = BackupCodec.fingerprint(phone))

        withTimeout(10_000) { started().forgetLeftoverSafetyCopySoon().join() }
        assertEquals(SafetyCopy.Kind.UNDO, status().kind)
        assertTrue(status().kept)
        assertFalse(note.exists())
    }

    @Test
    fun atStart_aNoteThatNoLongerMatchesThePhone_staysRemoveOnly() = runBlocking {
        val (phone, before) = phoneAndOther()
        SafetyCopy(dir).save(exported(before), restoring = BackupCodec.fingerprint(phone))
        // A player added since: the noted data isn't on the phone any more.
        val app = started()
        app.playerRepository.addPlayer("Perpetua", 25.0)

        app.forgetLeftoverSafetyCopy() // the same check, waited for
        assertEquals(SafetyCopy.Kind.UNSURE, status().kind)
        assertTrue(note.readText().startsWith("restoring:"))
    }
}
