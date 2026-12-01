package dev.zeroinput.program

import dev.zeroinput.program.LocalProgram.Error
import dev.zeroinput.program.LocalProgram.MAX_DATA_BYTES

internal class JsonOutput(private val budget: ProgramBudget) {
    private val output: StringBuilder
    private var usedBytes = 0

    init {
        budget.allocate(64 + 4 * 256)
        output = StringBuilder(256)
    }

    fun encode(value: Value): String {
        value(value, 1)
        budget.allocate(32 + output.length * 2)
        return output.toString()
    }

    private fun value(value: Value, level: Int) {
        budget.work()
        if (level > MAX_DEPTH) fail(Error.DEPTH)
        when (value) {
            Value.Null -> ascii("null")
            is Value.Truth -> ascii(if (value.value) "true" else "false")
            is Value.Number -> {
                budget.allocate(128)
                ascii(value.decimal.toPlainString())
            }
            is Value.Text -> string(value.text)
            is Value.Items -> {
                ascii("[")
                value.values.forEachIndexed { i, item ->
                    if (i > 0) ascii(",")
                    value(item, level + 1)
                }
                ascii("]")
            }
            is Value.Record -> {
                ascii("{")
                var first = true
                value.fields.forEach { (key, field) ->
                    if (!first) ascii(",")
                    first = false
                    string(key)
                    ascii(":")
                    value(field, level + 1)
                }
                ascii("}")
            }
        }
    }

    private fun string(text: String) {
        budget.work(1 + text.length / 64)
        ascii("\"")
        var i = 0
        var nextCheckpoint = 0
        while (i < text.length) {
            if (i >= nextCheckpoint) {
                budget.checkpoint()
                nextCheckpoint = i + 64
            }
            val ch = text[i++]
            when (ch) {
                '"' -> ascii("\\\"")
                '\\' -> ascii("\\\\")
                '\n' -> ascii("\\n")
                '\r' -> ascii("\\r")
                '\t' -> ascii("\\t")
                else -> when {
                    ch < ' ' -> {
                        room(6)
                        output.append("\\u00").append(HEX[ch.code / 16]).append(HEX[ch.code % 16])
                    }
                    ch.isHighSurrogate() -> {
                        room(4)
                        output.append(ch).append(text[i++])
                    }
                    else -> {
                        room(if (ch < '\u0080') 1 else if (ch < '\u0800') 2 else 3)
                        output.append(ch)
                    }
                }
            }
        }
        ascii("\"")
    }

    private fun ascii(text: String) {
        room(text.length)
        output.append(text)
    }

    private fun room(bytes: Int) {
        if (bytes > MAX_DATA_BYTES - usedBytes) fail(Error.OUTPUT_SIZE)
        usedBytes += bytes
        if (usedBytes > output.capacity()) {
            val capacity = maxOf(usedBytes, 2 * output.capacity() + 2)
            budget.allocate(64 + 4 * capacity)
            output.ensureCapacity(capacity)
        }
    }

    private companion object {
        const val HEX = "0123456789abcdef"
    }
}
