package io.github.valnrys.teambayes.data.backup

/** Deepest nesting of objects and arrays accepted. A backup needs 5. */
internal const val MAX_JSON_DEPTH = 32

/**
 * A strict syntax check of [text] as one JSON value (RFC 8259), run before the JSON
 * library builds its tree. The library is more forgiving than a backup reader should be:
 * it keeps the last of two equal keys, and accepts bare words such as `NaN`. This refuses:
 *
 * - anything outside the RFC's grammar (bare words, `01`, `1.`, `+1`, trailing commas,
 *   single quotes, comments, raw control characters in strings, bad escapes);
 * - a key repeated within one object (compared after unescaping);
 * - a lone surrogate, raw or escaped, anywhere in a string;
 * - nesting deeper than [MAX_JSON_DEPTH].
 *
 * One pass, no recursion and no backtracking, so hostile input can't blow the stack or hang.
 */
internal fun isStrictJson(text: String): Boolean = StrictJsonChecker(text).check()

private class StrictJsonChecker(private val s: String) {
    private var i = 0

    /** What each open container is, and its keys seen so far (objects only). */
    private val open = ArrayList<MutableSet<String>?>()

    fun check(): Boolean {
        skipSpace()
        if (!value()) return false
        skipSpace()
        return i == s.length
    }

    /** Reads one value, iteratively: containers are tracked on [open]. */
    private fun value(): Boolean {
        // state: expecting a value (possibly the first in a container).
        while (true) {
            skipSpace()
            if (i >= s.length) return false
            when (s[i]) {
                '{' -> {
                    if (open.size >= MAX_JSON_DEPTH) return false
                    i++
                    open.add(HashSet())
                    skipSpace()
                    if (peek() == '}') {
                        i++
                        open.removeAt(open.size - 1)
                    } else {
                        if (!key()) return false
                        continue // the member's value
                    }
                }
                '[' -> {
                    if (open.size >= MAX_JSON_DEPTH) return false
                    i++
                    open.add(null)
                    skipSpace()
                    if (peek() == ']') {
                        i++
                        open.removeAt(open.size - 1)
                    } else {
                        continue // the first element
                    }
                }
                '"' -> if (string() == null) return false
                't' -> if (!word("true")) return false
                'f' -> if (!word("false")) return false
                'n' -> if (!word("null")) return false
                else -> if (!number()) return false
            }
            // A value is done: close containers, or move to the next member/element.
            while (true) {
                if (open.isEmpty()) return true
                skipSpace()
                val keys = open[open.size - 1]
                val c = peek()
                if (c == ',') {
                    i++
                    if (keys != null && !key()) return false
                    break // next value
                }
                if (keys != null && c == '}' || keys == null && c == ']') {
                    i++
                    open.removeAt(open.size - 1)
                    continue
                }
                return false
            }
        }
    }

    /** Reads `"key" :` in the innermost object, refusing a repeat. */
    private fun key(): Boolean {
        skipSpace()
        if (peek() != '"') return false
        val key = string() ?: return false
        if (!open[open.size - 1]!!.add(key)) return false
        skipSpace()
        if (peek() != ':') return false
        i++
        return true
    }

    /** Reads a string starting at its quote; returns its unescaped text, or null if bad. */
    private fun string(): String? {
        i++ // opening quote
        val out = StringBuilder()
        while (true) {
            if (i >= s.length) return null
            val c = s[i++]
            when {
                c == '"' -> return if (wellFormed(out)) out.toString() else null
                c == '\\' -> {
                    if (i >= s.length) return null
                    when (s[i++]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (i + 4 > s.length) return null
                            var code = 0
                            repeat(4) {
                                val digit = asciiHex(s[i++])
                                if (digit < 0) return null
                                code = code * 16 + digit
                            }
                            out.append(code.toChar())
                        }
                        else -> return null
                    }
                }
                c.code < 0x20 -> return null
                else -> out.append(c)
            }
        }
    }

    /** [c]'s value as an ASCII hex digit, or -1. (Character.digit also takes fullwidth and other scripts' digits, which JSON doesn't.) */
    private fun asciiHex(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    /** True if [text] has no lone surrogate. */
    private fun wellFormed(text: CharSequence): Boolean {
        var k = 0
        while (k < text.length) {
            val c = text[k]
            if (Character.isHighSurrogate(c)) {
                if (k + 1 >= text.length || !Character.isLowSurrogate(text[k + 1])) return false
                k += 2
            } else if (Character.isLowSurrogate(c)) {
                return false
            } else {
                k++
            }
        }
        return true
    }

    /** `-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?` */
    private fun number(): Boolean {
        if (peek() == '-') i++
        when {
            peek() == '0' -> i++
            peek() in '1'..'9' -> digits()
            else -> return false
        }
        if (peek() == '.') {
            i++
            if (peek() !in '0'..'9') return false
            digits()
        }
        if (peek() == 'e' || peek() == 'E') {
            i++
            if (peek() == '+' || peek() == '-') i++
            if (peek() !in '0'..'9') return false
            digits()
        }
        return true
    }

    private fun digits() {
        while (peek() in '0'..'9') i++
    }

    private fun word(w: String): Boolean {
        if (!s.startsWith(w, i)) return false
        i += w.length
        return true
    }

    private fun skipSpace() {
        while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++
    }

    /** The current char, or NUL past the end (NUL never starts or continues a valid token). */
    private fun peek(): Char = if (i < s.length) s[i] else '\u0000'
}
