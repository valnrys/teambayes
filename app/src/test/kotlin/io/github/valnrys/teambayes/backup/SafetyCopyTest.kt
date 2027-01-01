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

    @Test fun none_atFirst() = runTest(dispatcher) {
        assertNull(copy().read())
        assertNull(copy().savedAt())
        copy().delete() // deleting nothing is fine
    }

    @Test fun save_makesTheFolder_andReadsBack() = runTest(dispatcher) {
        copy().save("{ \"ottoline\": 1 }\n")
        assertEquals("{ \"ottoline\": 1 }\n", copy().read())
        assertNotNull(copy().savedAt())
        assertTrue(File(dir, "before-restore.json").isFile)
        // No temporary file is left behind.
        assertEquals(listOf("before-restore.json"), dir.list()!!.toList())
    }

    @Test fun save_replacesTheOldCopyWhole() = runTest(dispatcher) {
        copy().save("a much longer first copy, with a tail")
        copy().save("short")
        assertEquals("short", copy().read())
    }

    @Test fun aFailedSave_keepsTheOldCopy() = runTest(dispatcher) {
        copy().save("old")
        // A folder where the temporary file goes: writing it fails.
        File(dir, "before-restore.json.tmp").mkdirs()
        try {
            copy().save("new")
            fail("expected the save to fail")
        } catch (_: IOException) {
        }
        assertEquals("old", copy().read())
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
        assertNull(copy().savedAt())
        assertFalse(File(dir, "before-restore.json.tmp").exists())
    }

    @Test fun keepsNonAsciiNames() = runTest(dispatcher) {
        copy().save("Zoë, Łucja, 佐藤")
        assertEquals("Zoë, Łucja, 佐藤", copy().read())
    }
}
