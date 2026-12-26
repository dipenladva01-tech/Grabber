package com.linksaver.grabber

/** Small JSON reader: objects become Map, arrays List, numbers Double. */
class Json private constructor(private val s: String) {
    private var i = 0

    private fun value(depth: Int): Any? {
        if (depth > 200) fail()
        space()
        return when (val c = peek()) {
            '{' -> obj(depth)
            '[' -> arr(depth)
            '"' -> str()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", null)
            else -> if (c == '-' || c.isDigit()) num() else fail()
        }
    }

    private fun obj(depth: Int): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        i++; space()
        if (peek() == '}') { i++; return out }
        while (true) {
            space(); if (peek() != '"') fail()
            val key = str()
            space(); if (next() != ':') fail()
            out[key] = value(depth + 1)
            space()
            when (next()) { ',' -> continue; '}' -> return out; else -> fail() }
        }
    }

    private fun arr(depth: Int): List<Any?> {
        val out = ArrayList<Any?>()
        i++; space()
        if (peek() == ']') { i++; return out }
        while (true) {
            out += value(depth + 1)
            space()
            when (next()) { ',' -> continue; ']' -> return out; else -> fail() }
        }
    }

    private fun str(): String {
        i++
        val b = StringBuilder()
        while (true) {
            when (val c = next()) {
                '"' -> return b.toString()
                '\\' -> when (val e = next()) {
                    'n' -> b.append('\n'); 't' -> b.append('\t'); 'r' -> b.append('\r')
                    'b' -> b.append('\b'); 'f' -> b.append('\u000C')
                    'u' -> {
                        if (i + 4 > s.length) fail()
                        b.append((s.substring(i, i + 4).toIntOrNull(16) ?: fail()).toChar()); i += 4
                    }
                    else -> b.append(e)
                }
                else -> b.append(c)
            }
        }
    }

    private fun num(): Double {
        val start = i
        while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
        return s.substring(start, i).toDoubleOrNull() ?: fail()
    }

    private fun word(w: String, v: Any?): Any? { if (!s.startsWith(w, i)) fail(); i += w.length; return v }
    private fun space() { while (i < s.length && s[i].isWhitespace()) i++ }
    private fun peek(): Char = if (i < s.length) s[i] else fail()
    private fun next(): Char = peek().also { i++ }
    private fun fail(): Nothing = throw IllegalArgumentException("Bad JSON at $i")

    companion object {
        fun parse(text: String): Any? = Json(text).run { value(0).also { space(); if (i != s.length) fail() } }
    }
}

@Suppress("UNCHECKED_CAST")
internal fun Any?.obj() = this as? Map<String, Any?>
internal fun Any?.list() = this as? List<*>
