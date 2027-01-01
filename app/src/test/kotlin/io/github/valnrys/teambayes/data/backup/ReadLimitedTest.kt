package io.github.valnrys.teambayes.data.backup

import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadLimitedTest {

    @Test
    fun `reads a stream up to the limit`() {
        val bytes = ByteArray(100) { it.toByte() }
        assertArrayEquals(bytes, readLimited(ByteArrayInputStream(bytes), maxBytes = 100))
        assertArrayEquals(ByteArray(0), readLimited(ByteArrayInputStream(ByteArray(0)), maxBytes = 100))
        assertArrayEquals(ByteArray(0), readLimited(ByteArrayInputStream(ByteArray(0)), maxBytes = 0))
    }

    @Test
    fun `one byte over the limit gives null`() {
        assertNull(readLimited(ByteArrayInputStream(ByteArray(101)), maxBytes = 100))
        assertNull(readLimited(ByteArrayInputStream(ByteArray(1)), maxBytes = 0))
    }

    @Test
    fun `the default limit is 5 MB`() {
        assertEquals(MAX_BACKUP_BYTES, readLimited(ByteArrayInputStream(ByteArray(MAX_BACKUP_BYTES)))!!.size)
        assertNull(readLimited(ByteArrayInputStream(ByteArray(MAX_BACKUP_BYTES + 1))))
    }

    @Test
    fun `an endless stream stops one byte past the limit`() {
        val endless = CountingStream()
        assertNull(readLimited(endless, maxBytes = 1_000_000))
        assertEquals(1_000_001L, endless.served)
    }

    @Test
    fun `a stream that trickles a byte at a time is read whole`() {
        val data = ByteArray(5_000) { (it * 7).toByte() }
        val trickle = object : InputStream() {
            var next = 0
            override fun read(): Int = if (next < data.size) data[next++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val c = read()
                if (c < 0) return -1
                b[off] = c.toByte()
                return 1
            }
        }
        assertArrayEquals(data, readLimited(trickle, maxBytes = data.size))
    }

    @Test
    fun `strict UTF-8 keeps a byte order mark and refuses bad bytes`() {
        assertEquals("\uFEFFé", strictUtf8(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 0xC3.toByte(), 0xA9.toByte())))
        assertNull(strictUtf8(byteArrayOf(0xC3.toByte())))
        assertTrue(strictUtf8(ByteArray(0)) == "")
    }

    /** Serves zero bytes forever, counting them. */
    private class CountingStream : InputStream() {
        var served = 0L
        override fun read(): Int {
            served++
            return 0
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            served += len
            return len
        }
    }
}
