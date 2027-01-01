package io.github.valnrys.teambayes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NamesTest {

    @Test
    fun `trims and collapses inner whitespace`() {
        assertEquals("Sam Smith", normaliseName("  Sam   Smith\t"))
        assertEquals("Sam Smith", normaliseName("Sam\u00a0Smith"))
    }

    @Test
    fun `composed and decomposed accents are the same name`() {
        assertEquals(normaliseName("Ren\u00e9"), normaliseName("Rene\u0301"))
        assertEquals("Ren\u00e9", normaliseName("Rene\u0301"))
    }

    @Test
    fun `case is kept`() {
        assertEquals("sAM", normaliseName("sAM"))
    }

    @Test
    fun `a name is cut to length without splitting a character`() {
        assertEquals("Ottoline", cutName("Ottoline", 60))
        assertEquals("a".repeat(60), cutName("a".repeat(70), 60))
        // A one-unit character at the end is kept.
        assertEquals("a".repeat(59) + "\u26BD", cutName("a".repeat(59) + "\u26BD\uFE0F", 60))
        // A trophy (two UTF-16 units) that would be split goes whole.
        assertEquals("a".repeat(59), cutName("a".repeat(59) + "\uD83C\uDFC6" + "b", 60))
        assertEquals("a".repeat(58) + "\uD83C\uDFC6", cutName("a".repeat(58) + "\uD83C\uDFC6b", 60))
        // Every cut of a long name of trophies is whole trophies.
        val trophies = "\uD83C\uDFC6".repeat(40)
        for (max in 0..80) {
            val cut = cutName(trophies, max)
            assertEquals(0, cut.length % 2)
            assertTrue(cut.length <= max)
        }
    }

    @Test
    fun `blank stays blank`() {
        assertEquals("", normaliseName(" \t "))
    }
}
