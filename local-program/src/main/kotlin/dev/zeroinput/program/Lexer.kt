package dev.zeroinput.program

import dev.zeroinput.program.LocalProgram.Error
import dev.zeroinput.program.LocalProgram.Input
import dev.zeroinput.program.TokenKind.*

internal enum class TokenKind {
    END, IDENTIFIER, STRING, NUMBER, LET, IF, THEN, ELSE, TRUE, FALSE, NULL,
    LPAR, RPAR, LBRACE, RBRACE, LBRACK, RBRACK, COMMA, DOT, COLON, SEMICOLON,
    PLUS, MINUS, STAR, SLASH, ASSIGN, ARROW, EQ, NE, LT, LE, GT, GE, BANG,
}

internal data class Token(val kind: TokenKind, val at: Int, val text: String = "")

internal class Lexer(private val text: String, val input: Input, private val budget: ProgramBudget) {
    private var cursor = 0

    init {
        val limit = if (input == Input.SOURCE) LocalProgram.MAX_SOURCE_BYTES else LocalProgram.MAX_DATA_BYTES
        budget.measure(text, limit, input)
    }

    fun next(): Token {
        budget.work()
        while (peek() in " \r\n\t") advance()
        val start = cursor
        if (start == text.length) return token(END, start)
        val ch = text[cursor++]
        val kind = when (ch) {
            '(' -> LPAR
            ')' -> RPAR
            '{' -> LBRACE
            '}' -> RBRACE
            '[' -> LBRACK
            ']' -> RBRACK
            ',' -> COMMA
            '.' -> DOT
            ':' -> COLON
            ';' -> SEMICOLON
            '+' -> PLUS
            '-' -> MINUS
            '*' -> STAR
            '/' -> SLASH
            '!' -> if (take('=')) NE else BANG
            '<' -> if (take('=')) LE else LT
            '>' -> if (take('=')) GE else GT
            '=' -> when {
                take('=') -> EQ
                take('>') -> ARROW
                else -> ASSIGN
            }
            '"' -> return string(start)
            else -> when {
                ch.isAsciiDigit() -> return number(start)
                ch.startsName() -> return name(start)
                else -> error(Error.SYNTAX, start)
            }
        }
        return token(kind, start)
    }

    fun error(error: Error, at: Int): Nothing = fail(error, input, at)

    private fun token(kind: TokenKind, at: Int, value: String = ""): Token {
        budget.allocate(32)
        return Token(kind, at, value)
    }

    private fun name(start: Int): Token {
        while (peek().startsName() || peek().isAsciiDigit()) advance()
        val value = slice(start)
        val kind = when (value) {
            "let" -> LET
            "if" -> IF
            "then" -> THEN
            "else" -> ELSE
            "true" -> TRUE
            "false" -> FALSE
            "null" -> NULL
            else -> IDENTIFIER
        }
        return token(kind, start, value)
    }

    private fun number(start: Int): Token {
        while (peek().isAsciiDigit()) advance()
        if (peek() == '.' && text.getOrNull(cursor + 1)?.isAsciiDigit() == true) {
            cursor++
            while (peek().isAsciiDigit()) advance()
        }
        val length = cursor - start
        if (length > 19) error(Error.NUMBER_RANGE, start)
        if (text[start] == '0' && text.getOrNull(start + 1)?.isAsciiDigit() == true) error(Error.SYNTAX, start)
        return token(NUMBER, start, slice(start))
    }

    private fun slice(start: Int): String {
        budget.allocate(32 + 2 * (cursor - start))
        budget.work(1 + (cursor - start) / 64)
        return text.substring(start, cursor)
    }

    private fun string(start: Int): Token {
        val contentStart = cursor
        var length = 0
        var high = false
        while (cursor < text.length && peek() != '"') {
            if (length % 64 == 0) budget.checkpoint()
            val ch = stringUnit()
            if (high != ch.isLowSurrogate()) error(Error.INVALID_UNICODE, start)
            high = ch.isHighSurrogate()
            length++
        }
        if (cursor == text.length) error(Error.SYNTAX, start)
        if (high) error(Error.INVALID_UNICODE, start)
        budget.work(1 + length / 64)
        budget.allocate(64 + 6 * length)
        val decoded = StringBuilder(length)
        cursor = contentStart
        repeat(length) {
            if (it % 64 == 0) budget.checkpoint()
            decoded.append(stringUnit())
        }
        cursor++
        return token(STRING, start, decoded.toString())
    }

    private fun stringUnit(): Char {
        val at = cursor
        val ch = text[cursor++]
        if (ch < ' ') error(Error.SYNTAX, at)
        return if (ch == '\\') escape(at) else ch
    }

    private fun escape(at: Int): Char {
        if (cursor == text.length) error(Error.SYNTAX, at)
        return when (text[cursor++]) {
            '"' -> '"'
            '\\' -> '\\'
            '/' -> '/'
            'b' -> '\b'
            'f' -> '\u000c'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                if (text.length - cursor < 4) error(Error.SYNTAX, at)
                var code = 0
                repeat(4) {
                    val digit = when (val ch = text[cursor++]) {
                        in '0'..'9' -> ch - '0'
                        in 'a'..'f' -> ch - 'a' + 10
                        in 'A'..'F' -> ch - 'A' + 10
                        else -> error(Error.SYNTAX, at)
                    }
                    code = code * 16 + digit
                }
                code.toChar()
            }
            else -> error(Error.SYNTAX, at)
        }
    }

    private fun peek(): Char = text.getOrElse(cursor) { '\u0000' }

    private fun take(ch: Char): Boolean {
        if (peek() != ch) return false
        advance()
        return true
    }

    private fun advance() {
        cursor++
        if (cursor % 64 == 0) budget.checkpoint()
    }
}

private fun Char.isAsciiDigit() = this in '0'..'9'
private fun Char.startsName() = this in 'a'..'z' || this in 'A'..'Z' || this == '_'
