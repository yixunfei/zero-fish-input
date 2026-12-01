package dev.zeroinput.program

import dev.zeroinput.program.LocalProgram.Error
import dev.zeroinput.program.TokenKind.*

internal open class Parser(protected val lexer: Lexer, protected val budget: ProgramBudget) {
    protected var current = lexer.next()
        private set

    protected fun take(): Token = current.also { current = lexer.next() }

    protected fun expect(kind: TokenKind): Token {
        if (current.kind != kind) lexer.error(Error.SYNTAX, current.at)
        return take()
    }

    protected fun match(kind: TokenKind): Boolean {
        if (current.kind != kind) return false
        take()
        return true
    }

    protected fun depth(depth: Int) {
        if (depth > MAX_DEPTH) lexer.error(Error.DEPTH, current.at)
    }

    protected fun <T> elements(end: TokenKind, read: () -> T): List<T> {
        budget.allocate(64)
        val values = ArrayList<T>()
        if (match(end)) return values
        do {
            if (values.size == MAX_COLLECTION_SIZE) lexer.error(Error.COLLECTION, current.at)
            budget.allocate(32)
            values.add(read())
        } while (match(COMMA))
        expect(end)
        return values
    }

    protected fun <T> fields(readName: () -> Token, read: () -> T): Map<String, T> {
        budget.allocate(128)
        val values = LinkedHashMap<String, T>()
        if (match(RBRACE)) return values
        do {
            if (values.size == MAX_COLLECTION_SIZE) lexer.error(Error.COLLECTION, current.at)
            val name = readName()
            if (values.containsKey(name.text)) lexer.error(Error.DUPLICATE_FIELD, name.at)
            expect(COLON)
            budget.allocate(128)
            values[name.text] = read()
        } while (match(COMMA))
        expect(RBRACE)
        return values
    }

    protected fun end() {
        if (current.kind != END) lexer.error(Error.SYNTAX, current.at)
    }
}

internal class ParameterParser(lexer: Lexer, budget: ProgramBudget) : Parser(lexer, budget) {
    private val decimals = Decimals(budget, lexer.input)

    fun parse(): Value = value(1).also { end() }

    private fun value(level: Int): Value {
        depth(level)
        budget.allocate(32)
        val token = take()
        return when (token.kind) {
            NULL -> Value.Null
            TRUE -> Value.Truth(true)
            FALSE -> Value.Truth(false)
            STRING -> Value.Text(token.text)
            NUMBER -> decimals.literal(token)
            MINUS -> {
                val digits = expect(NUMBER)
                if (digits.at != token.at + 1) lexer.error(Error.SYNTAX, token.at)
                decimals.literal(digits, negative = true)
            }
            LBRACK -> Value.Items(elements(RBRACK) { value(level + 1) })
            LBRACE -> Value.Record(fields({ expect(STRING) }) { value(level + 1) })
            else -> lexer.error(Error.SYNTAX, token.at)
        }
    }
}
