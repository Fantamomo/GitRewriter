package com.fantamomo.git.rewriter.util

import kotlinx.io.EOFException

class StringReader(val text: String) {

    val length: Int
        get() = text.length

    val remainingLength: Int
        get() = length - cursor

    val remaining: String
        get() = text.substring(cursor)

    val consumed: String
        get() = text.substring(0, cursor)

    // points to the next character to be read
    var cursor = 0
        set(value) {
            require(value in 0..length) {
                "cursor must be between 0 and $length"
            }
            field = value
        }

    operator fun hasNext() = cursor < length

    fun canRead(length: Int = 1): Boolean = length in 0..remainingLength

    fun read(): Char {
        if (!hasNext()) throw EOFException("no more characters to read")
        return text[cursor++]
    }

    fun readOrNull(): Char? =
        if (hasNext()) read() else null

    fun peek(offset: Int = 0): Char {
        require(offset >= 0)
        if (offset >= remainingLength) {
            throw EOFException("no more characters to read")
        }
        return text[cursor + offset]
    }

    fun peekOrNull(offset: Int = 0): Char? {
        require(offset >= 0)
        return if (offset < remainingLength) text[cursor + offset] else null
    }

    fun skip(count: Int = 1) {
        require(count >= 0)
        if (!canRead(count)) throw EOFException("not enough characters")
        cursor += count
    }

    fun read(count: Int): String {
        require(count >= 0)
        if (!canRead(count)) throw EOFException("not enough characters")
        val start = cursor
        cursor += count
        return text.substring(start, cursor)
    }

    fun readRemaining(): String =
        read(remainingLength)

    fun readWhile(predicate: (Char) -> Boolean): String {
        val start = cursor
        while (hasNext() && predicate(peek())) skip()
        return text.substring(start, cursor)
    }

    fun skipWhile(predicate: (Char) -> Boolean) {
        while (hasNext() && predicate(peek())) skip()
    }

    /**
     * Reads until the delimiter and consumes it.
     * If the delimiter is not found, the cursor remains unchanged.
     */
    fun readUntil(delimiter: Char): String {
        val start = cursor
        val end = text.indexOf(delimiter, start)

        require(end != -1) {
            "delimiter '$delimiter' not found at position $cursor"
        }

        cursor = end + 1
        return text.substring(start, end)
    }

    fun readUntil(delimiter: String): String {
        require(delimiter.isNotEmpty())

        val start = cursor
        val end = text.indexOf(delimiter, start)

        require(end != -1) {
            "delimiter '$delimiter' not found at position $cursor"
        }

        cursor = end + delimiter.length
        return text.substring(start, end)
    }

    fun skipAll(vararg chars: Char) {
        skipWhile { it in chars }
    }

    fun skipWhitespace() {
        skipWhile { it.isWhitespace() }
    }

    fun matches(char: Char): Boolean =
        peekOrNull() == char

    fun matches(value: String, ignoreCase: Boolean = false): Boolean =
        text.startsWith(value, cursor, ignoreCase)

    fun consume(char: Char): Boolean {
        if (!matches(char)) return false
        skip()
        return true
    }

    fun consume(value: String, ignoreCase: Boolean = false): Boolean {
        if (!matches(value, ignoreCase)) return false
        skip(value.length)
        return true
    }

    fun expect(char: Char) {
        require(consume(char)) {
            "expected '$char' at position $cursor"
        }
    }

    fun expect(value: String, ignoreCase: Boolean = false) {
        require(consume(value, ignoreCase)) {
            "expected '$value' at position $cursor"
        }
    }

    /**
     * Reads a whitespace-delimited argument.
     *
     * Supports single quotes, double quotes, escaped characters
     * and concatenated quoted/unquoted segments.
     *
     * Examples:
     *   hello
     *   "hello world"
     *   'hello world'
     *   hello\ world
     *   --name="John Doe"
     *
     * On failure, the cursor remains unchanged.
     */
    fun readText(): String {
        val start = cursor

        try {
            skipWhitespace()

            if (!hasNext()) {
                throw EOFException("no more arguments to read")
            }

            return buildString {
                while (hasNext() && !peek().isWhitespace()) {
                    when (val char = read()) {
                        '"', '\'' -> append(readQuotedContent(char))
                        '\\' -> append(readEscapedChar())
                        else -> append(char)
                    }
                }
            }
        } catch (e: Exception) {
            cursor = start
            throw e
        }
    }

    fun readTextOrNull(): String? {
        skipWhitespace()
        return if (hasNext()) readText() else null
    }

    /**
     * Reads a quoted string, excluding its surrounding quotes.
     */
    fun readQuotedText(): String {
        val start = cursor

        try {
            val quote = read()

            require(quote == '"' || quote == '\'') {
                "expected quote at position $start"
            }

            return readQuotedContent(quote)
        } catch (e: Exception) {
            cursor = start
            throw e
        }
    }

    private fun readQuotedContent(quote: Char): String = buildString {
        while (hasNext()) {
            when (val char = read()) {
                quote -> return@buildString
                '\\' -> append(readEscapedChar())
                else -> append(char)
            }
        }

        throw IllegalArgumentException(
            "unterminated quoted string at position $cursor"
        )
    }

    private fun readEscapedChar(): Char {
        if (!hasNext()) {
            throw IllegalArgumentException(
                "incomplete escape sequence at position $cursor"
            )
        }

        return read()
    }

    fun readInt(): Int =
        readText().toInt()

    fun readLong(): Long =
        readText().toLong()

    fun readDouble(): Double =
        readText().toDouble()

    fun readBoolean(): Boolean =
        readText().toBooleanStrict()

    fun readArguments(): List<String> = buildList {
        while (true) {
            add(readTextOrNull() ?: break)
        }
    }

    fun reset() {
        cursor = 0
    }

    fun copy(): StringReader =
        StringReader(text).also { it.cursor = cursor }
}