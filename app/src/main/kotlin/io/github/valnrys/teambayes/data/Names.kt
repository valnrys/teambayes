package io.github.valnrys.teambayes.data

import java.text.Normalizer

private val whitespaceRun = Regex("[\\s\\p{Z}]+")

/**
 * Puts a player's name in the one form we store and compare.
 *
 * - Unicode NFC: "e" followed by a combining accent becomes the single letter "\u00e9", so
 *   the same name typed on different keyboards is the same name.
 * - Leading and trailing spaces are removed.
 * - Any run of spaces (including tabs and non-breaking spaces) inside becomes one space: "Sam  Smith" is "Sam Smith".
 *
 * Case is kept as typed; comparing ignores it. Repositories call this for you, so UI code
 * only needs it to check a name (for example, to warn about a duplicate) before saving.
 */
fun normaliseName(name: String): String =
    Normalizer.normalize(name, Normalizer.Form.NFC).trim().replace(whitespaceRun, " ")

/**
 * [text] cut to at most [max] UTF-16 units (the unit a backup's 60-character limit counts),
 * never in the middle of a character. An emoji or other character outside the basic range
 * takes two units; if the cut would split one, it's left out whole. A split one would be a
 * broken name that a backup refuses to hold.
 */
fun cutName(text: String, max: Int): String {
    if (text.length <= max) return text
    val end = if (max > 0 && Character.isHighSurrogate(text[max - 1]) && Character.isLowSurrogate(text[max])) max - 1 else max
    return text.substring(0, end)
}
