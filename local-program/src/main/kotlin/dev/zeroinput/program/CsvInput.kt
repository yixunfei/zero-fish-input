package dev.zeroinput.program

import dev.zeroinput.program.LocalProgram.Input
import dev.zeroinput.program.LocalWorkflow.Column
import dev.zeroinput.program.LocalWorkflow.ColumnType

internal class CsvInput(private val csv: String, private val budget: ProgramBudget) {
    private var cursor = if (csv.startsWith('\uFEFF')) 1 else 0
    private var nextCheckpoint = 0

    fun encode(columns: List<Column>): String {
        budget.measure(csv, LocalProgram.MAX_DATA_BYTES, Input.PARAMETERS)
        val names = row()
        require(names.size == columns.size && names.toSet() == columns.map { it.name }.toSet())
        val mapping = names.map { name -> columns.single { it.name == name } }
        val rows = ArrayList<Value>()
        while (cursor < csv.length) {
            require(rows.size < 512)
            val cells = row()
            require(cells.size == names.size)
            budget.allocate(128 + cells.size * 128)
            val record = LinkedHashMap<String, Value>()
            for ((index, cell) in cells.withIndex()) {
                val column = mapping[index]
                record[column.name] = if (column.type == ColumnType.TEXT) Value.Text(cell)
                    else decimal(cell)
            }
            rows.add(Value.Record(record))
        }
        return JsonOutput(budget).encode(Value.Items(rows))
    }

    private fun decimal(cell: String): Value.Number {
        require(cell.length in 1..20 && cell.none(Char::isWhitespace))
        val value = ParameterParser(Lexer(cell, Input.PARAMETERS, budget), budget).parse()
        return value as? Value.Number ?: throw IllegalArgumentException()
    }

    private fun row(): List<String> {
        require(cursor < csv.length)
        budget.allocate(128)
        val cells = ArrayList<String>()
        while (true) {
            require(cells.size < 16)
            budget.work()
            cells.add(if (peek() == '"') quoted() else unquoted())
            when (peek()) {
                ',' -> advance()
                '\n' -> { advance(); return cells }
                '\r' -> {
                    advance()
                    require(peek() == '\n')
                    advance()
                    return cells
                }
                else -> {
                    require(cursor == csv.length)
                    return cells
                }
            }
        }
    }

    private fun unquoted(): String {
        val start = cursor
        while (cursor < csv.length && peek() !in ",\r\n") {
            require(peek() != '"')
            advance()
        }
        budget.allocate(32 + (cursor - start) * 2)
        return csv.substring(start, cursor)
    }

    private fun quoted(): String {
        advance()
        val start = cursor
        while (cursor < csv.length) {
            if (peek() != '"') advance()
            else {
                val end = cursor
                advance()
                if (peek() != '"') {
                    budget.allocate(64 + (end - start) * 6)
                    return csv.substring(start, end).replace("\"\"", "\"")
                }
                advance()
            }
        }
        throw IllegalArgumentException()
    }

    private fun peek() = csv.getOrNull(cursor) ?: '\u0000'

    private fun advance() {
        cursor++
        if (cursor >= nextCheckpoint) {
            budget.checkpoint()
            nextCheckpoint = cursor + 64
        }
    }
}
