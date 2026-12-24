package com.example.updates

/**
 * Minimal, strict RFC 8259 JSON parser with zero external or Android dependencies
 * so release and metadata parsing runs identically on Android and pure JVM unit tests.
 */
internal class UpdateJsonParser private constructor(private val input: String) {
    private var index = 0

    companion object {
        fun parseObject(json: String): Map<String, Any?> {
            val parser = UpdateJsonParser(json)
            parser.skipWhitespace()
            val value = parser.readObject()
            parser.skipWhitespace()
            if (parser.index != parser.input.length) {
                throw IllegalArgumentException("Unexpected trailing characters in JSON.")
            }
            return value
        }
    }

    private fun skipWhitespace() {
        while (index < input.length && input[index] in " \t\r\n") {
            index++
        }
    }

    private fun peek(): Char {
        if (index >= input.length) {
            throw IllegalArgumentException("Unexpected end of JSON input.")
        }
        return input[index]
    }

    private fun readValue(): Any? {
        skipWhitespace()
        return when (peek()) {
            '{' -> readObject()
            '[' -> readArray()
            '"' -> readString()
            't' -> readLiteral("true", true)
            'f' -> readLiteral("false", false)
            'n' -> readLiteral("null", null)
            '-', in '0'..'9' -> readNumber()
            else -> throw IllegalArgumentException("Unexpected token '${peek()}' at position $index.")
        }
    }

    private fun readObject(): Map<String, Any?> {
        expect('{')
        skipWhitespace()
        val result = linkedMapOf<String, Any?>()
        if (peek() == '}') {
            index++
            return result
        }
        while (true) {
            skipWhitespace()
            val key = readString()
            skipWhitespace()
            expect(':')
            val value = readValue()
            result[key] = value
            skipWhitespace()
            when (peek()) {
                ',' -> index++
                '}' -> {
                    index++
                    return result
                }
                else -> throw IllegalArgumentException("Expected ',' or '}' at position $index.")
            }
        }
    }

    private fun readArray(): List<Any?> {
        expect('[')
        skipWhitespace()
        val result = mutableListOf<Any?>()
        if (peek() == ']') {
            index++
            return result
        }
        while (true) {
            result.add(readValue())
            skipWhitespace()
            when (peek()) {
                ',' -> index++
                ']' -> {
                    index++
                    return result
                }
                else -> throw IllegalArgumentException("Expected ',' or ']' at position $index.")
            }
        }
    }

    private fun readString(): String {
        expect('"')
        val sb = StringBuilder()
        while (index < input.length) {
            val c = input[index++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (index >= input.length) {
                        throw IllegalArgumentException("Unterminated escape sequence in JSON string.")
                    }
                    when (val esc = input[index++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (index + 4 > input.length) {
                                throw IllegalArgumentException("Invalid unicode escape in JSON string.")
                            }
                            val hex = input.substring(index, index + 4)
                            val code = hex.toIntOrNull(16)
                                ?: throw IllegalArgumentException("Invalid hex escape '\\u$hex'.")
                            sb.append(code.toChar())
                            index += 4
                        }
                        else -> throw IllegalArgumentException("Invalid escape '\\$esc' in JSON string.")
                    }
                }
                else -> {
                    if (c.code < 0x20) {
                        throw IllegalArgumentException("Unescaped control character in JSON string.")
                    }
                    sb.append(c)
                }
            }
        }
        throw IllegalArgumentException("Unterminated JSON string.")
    }

    private fun readLiteral(expected: String, value: Any?): Any? {
        if (!input.startsWith(expected, index)) {
            throw IllegalArgumentException("Expected '$expected' at position $index.")
        }
        index += expected.length
        return value
    }

    private fun readNumber(): Number {
        val start = index
        if (input[index] == '-') index++
        if (index >= input.length || !input[index].isDigit()) {
            throw IllegalArgumentException("Invalid number at position $start.")
        }
        if (input[index] == '0') {
            index++
        } else {
            while (index < input.length && input[index].isDigit()) index++
        }
        var isFloat = false
        if (index < input.length && input[index] == '.') {
            isFloat = true
            index++
            if (index >= input.length || !input[index].isDigit()) {
                throw IllegalArgumentException("Invalid fractional number at position $start.")
            }
            while (index < input.length && input[index].isDigit()) index++
        }
        if (index < input.length && (input[index] == 'e' || input[index] == 'E')) {
            isFloat = true
            index++
            if (index < input.length && (input[index] == '+' || input[index] == '-')) index++
            if (index >= input.length || !input[index].isDigit()) {
                throw IllegalArgumentException("Invalid exponent in number at position $start.")
            }
            while (index < input.length && input[index].isDigit()) index++
        }
        val raw = input.substring(start, index)
        return if (isFloat) {
            raw.toDoubleOrNull() ?: throw IllegalArgumentException("Invalid decimal '$raw'.")
        } else {
            raw.toLongOrNull() ?: throw IllegalArgumentException("Invalid integer '$raw'.")
        }
    }

    private fun expect(expected: Char) {
        if (index >= input.length || input[index] != expected) {
            throw IllegalArgumentException("Expected '$expected' at position $index.")
        }
        index++
    }
}
