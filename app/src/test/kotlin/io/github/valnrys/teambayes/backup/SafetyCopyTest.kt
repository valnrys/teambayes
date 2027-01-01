package io.github.valnrys.teambayes.backup

import java.io.File
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SafetyCopyTest {
    @get:Rule val temp = TemporaryFolder()

    private val dispatcher = UnconfinedTestDispatcher()
    private val dir get() = File(temp.root, "backup")
    private fun copy() = SafetyCopy(dir, dispatcher)

    @Test fun aDeleteThatLeavesTheCopy_throws() = runTest(dispatcher) {
        copy().save("before")
        dir.setWritable(false) // its folder can't be changed, so the file can't be removed
        try {
            copy().delete()
            fail("A copy that's still there must not count as deleted")
        } catch (_: IOException) {
            // expected
        } finally {
            dir.setWritable(true)
        }
        assertTrue(copy().status().kept)
    }

    @Test fun none_atFirst() = runTest(dispatcher) {
        assertNull(copy().read())
        assertNull(copy().status().savedAt)
        copy().delete() // deleting nothing is fine
    }

    @Test fun save_makesTheFolder_andReadsBack() = runTest(dispatcher) {
        copy().save("{ \"ottoline\": 1 }\n")
        assertEquals("{ \"ottoline\": 1 }\n", copy().read())
        assertNotNull(copy().status().savedAt)
        assertTrue(File(dir, "before-restore.json").isFile)
        // No temporary file is left behind.
        assertEquals(listOf("before-restore.json"), dir.list()!!.toList())
    }

    @Test fun save_neverReplacesAnEarlierCopy() = runTest(dispatcher) {
        copy().save("the copy from before the first restore")
        try {
            copy().save("a later one")
            fail("expected the save to be refused")
        } catch (_: IOException) {
        }
        assertEquals("the copy from before the first restore", copy().read())
        assertTrue(copy().status().kept)
    }

    @Test fun aFailedSave_leavesNoCopyAndNoHalfFile() = runTest(dispatcher) {
        dir.mkdirs()
        // A folder where the temporary file goes: writing it fails.
        File(dir, "before-restore.json.tmp").mkdirs()
        try {
            copy().save("new")
            fail("expected the save to fail")
        } catch (_: IOException) {
        }
        assertNull(copy().read())
        assertFalse(copy().status().kept)
    }

    @Test fun aCopyStampedAtOrBefore1970_isStillKept_withNoTime() = runTest(dispatcher) {
        copy().save("from a phone whose clock said 1970")
        copy().markUndo()
        File(dir, "before-restore.json").setLastModified(0)
        assertEquals(SafetyCopy.Status(kept = true, savedAt = null, kind = SafetyCopy.Kind.UNDO), copy().status())
        assertTrue(copy().status().kept)
    }

    @Test fun aNoteThatCantBeWritten_leavesNoHalfWrittenFileBehind() = runTest(dispatcher) {
        copy().save("before")
        copy().markUndo()
        // Something in the note's place that a file can't be renamed over.
        val note = File(temp.root, "backup-copy-note")
        note.mkdirs()
        File(note, "in the way").writeText("x")
        try {
            copy().markUndoing("fingerprint")
            fail("expected the note to fail")
        } catch (_: IOException) {
        }
        assertFalse(File(temp.root, "backup-copy-note.tmp").exists())
    }

    @Test fun delete_alsoRemovesALeftoverHalfWrittenNote() = runTest(dispatcher) {
        copy().save("before")
        copy().markUndo()
        val tmp = File(temp.root, "backup-copy-note.tmp")
        tmp.writeText("undo")
        copy().delete()
        assertFalse(tmp.exists())
        assertFalse(File(temp.root, "backup-copy-note").exists())
    }

    @Test fun aLeftoverTemporaryFile_fromACrash_isNotACopy_andIsWrittenOver() = runTest(dispatcher) {
        dir.mkdirs()
        File(dir, "before-restore.json.tmp").writeText("half a fi")
        assertFalse(copy().status().kept)
        copy().save("whole")
        assertEquals("whole", copy().read())
    }

    @Test fun aSaveWithNoFolder_fails() = runTest(dispatcher) {
        dir.writeText("a file where the folder should be")
        try {
            copy().save("new")
            fail("expected the save to fail")
        } catch (_: IOException) {
        }
    }

    @Test fun delete_removesIt_andAnyLeftoverTemporaryFile() = runTest(dispatcher) {
        copy().save("old")
        File(dir, "before-restore.json.tmp").writeText("left from a crash")
        copy().delete()
        assertNull(copy().read())
        assertNull(copy().status().savedAt)
        assertFalse(File(dir, "before-restore.json.tmp").exists())
    }

    @Test fun keepsNonAsciiNames() = runTest(dispatcher) {
        copy().save("Zoë, Łucja, 佐藤")
        assertEquals("Zoë, Łucja, 佐藤", copy().read())
    }
}
