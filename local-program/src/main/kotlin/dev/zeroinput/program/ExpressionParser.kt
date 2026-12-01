package dev.zeroinput.program

import dev.zeroinput.program.LocalProgram.Error
import dev.zeroinput.program.TokenKind.*

internal sealed class Expr(val at: Int) {
    class Literal(at: Int, val value: Value) : Expr(at)
    class Variable(at: Int, val name: String) : Expr(at)
    class Field(at: Int, val record: Expr, val name: String) : Expr(at)
    class Let(at: Int, val name: String, val assigned: Expr, val body: Expr) : Expr(at)
    class Choose(at: Int, val condition: Expr, val yes: Expr, val no: Expr) : Expr(at)
    class Unary(at: Int, val op: TokenKind, val target: Expr) : Expr(at)
    class Binary(at: Int, val op: TokenKind, val left: Expr, val right: Expr) : Expr(at)
    class Record(at: Int, val fields: Map<String, Expr>) : Expr(at)
    class Items(at: Int, val items: List<Expr>) : Expr(at)
    class Sum(at: Int, val items: Expr) : Expr(at)
    class Project(at: Int, val op: Projection, val items: Expr, val name: String, val body: Expr) : Expr(at)
}

internal enum class Projection { MAP, FILTER, SORT }

internal class ExpressionParser(lexer: Lexer, budget: ProgramBudget) : Parser(lexer, budget) {
    private val decimals = Decimals(budget, lexer.input)
    private val names = ArrayList<String>(MAX_DEPTH + 1)
    private var nodes = 0

    fun parse(): Expr {
        budget.allocate(256)
        names.add("input")
        val tree = expression(1)
        end()
        validateDepth(tree, 1)
        return tree
    }

    private fun expression(level: Int, minPrecedence: Int = 0): Expr {
        depth(level)
        var result = prefix(level)
        while (true) {
            val op = current
            if (op.kind == DOT) {
                take()
                val name = expect(IDENTIFIER)
                result = node(op.at) { Expr.Field(op.at, result, name.text) }
                continue
            }
            val precedence = when (op.kind) {
                EQ, NE -> 1
                LT, LE, GT, GE -> 2
                PLUS, MINUS -> 3
                STAR, SLASH -> 4
                else -> return result
            }
            if (precedence < minPrecedence) return result
            take()
            val right = expression(level + 1, precedence + 1)
            result = node(op.at) { Expr.Binary(op.at, op.kind, result, right) }
        }
    }

    private fun prefix(level: Int): Expr {
        val token = take()
        val child = level + 1
        return when (token.kind) {
            TRUE -> node(token.at) { Expr.Literal(token.at, Value.Truth(true)) }
            FALSE -> node(token.at) { Expr.Literal(token.at, Value.Truth(false)) }
            NULL -> node(token.at) { Expr.Literal(token.at, Value.Null) }
            STRING -> node(token.at) { Expr.Literal(token.at, Value.Text(token.text)) }
            NUMBER -> node(token.at) { Expr.Literal(token.at, decimals.literal(token)) }
            LPAR -> expression(child).also { expect(RPAR) }
            LBRACK -> node(token.at) { Expr.Items(token.at, elements(RBRACK) { expression(child) }) }
            LBRACE -> node(token.at) { Expr.Record(token.at, fields(::fieldName) { expression(child) }) }
            IDENTIFIER -> {
                if (match(LPAR)) call(token, child)
                else {
                    budget.work(1 + token.text.length / 64 * names.size)
                    if (token.text !in names) lexer.error(Error.UNKNOWN_VARIABLE, token.at)
                    node(token.at) { Expr.Variable(token.at, token.text) }
                }
            }
            LET -> binding(token, child)
            IF -> choice(token, child)
            BANG, MINUS -> node(token.at) { Expr.Unary(token.at, token.kind, expression(child, 5)) }
            else -> lexer.error(Error.SYNTAX, token.at)
        }
    }

    private fun fieldName(): Token = if (current.kind == STRING) take() else expect(IDENTIFIER)

    private fun binding(token: Token, child: Int): Expr {
        val name = expect(IDENTIFIER).text
        expect(ASSIGN)
        val assigned = expression(child)
        expect(SEMICOLON)
        val body = scoped(name, child)
        return node(token.at) { Expr.Let(token.at, name, assigned, body) }
    }

    private fun choice(token: Token, child: Int): Expr {
        val condition = expression(child)
        expect(THEN)
        val yes = expression(child)
        expect(ELSE)
        val no = expression(child)
        return node(token.at) { Expr.Choose(token.at, condition, yes, no) }
    }

    private fun call(token: Token, child: Int): Expr {
        if (token.text == "sum") {
            val items = expression(child)
            expect(RPAR)
            return node(token.at) { Expr.Sum(token.at, items) }
        }
        val op = when (token.text) {
            "map" -> Projection.MAP
            "filter" -> Projection.FILTER
            "sortBy" -> Projection.SORT
            else -> lexer.error(Error.SYNTAX, token.at)
        }
        val items = expression(child)
        expect(COMMA)
        val name = expect(IDENTIFIER).text
        expect(ARROW)
        val body = scoped(name, child)
        expect(RPAR)
        return node(token.at) { Expr.Project(token.at, op, items, name, body) }
    }

    private fun scoped(name: String, level: Int): Expr {
        names.add(name)
        return expression(level).also { names.removeAt(names.lastIndex) }
    }

    private inline fun node(at: Int, create: () -> Expr): Expr {
        if (++nodes > MAX_NODES) lexer.error(Error.NODES, at)
        budget.allocate(64)
        return create()
    }

    private fun validateDepth(expr: Expr, level: Int) {
        budget.work()
        if (level > MAX_DEPTH) lexer.error(Error.DEPTH, expr.at)
        val next = level + 1
        when (expr) {
            is Expr.Literal, is Expr.Variable -> Unit
            is Expr.Field -> validateDepth(expr.record, next)
            is Expr.Unary -> validateDepth(expr.target, next)
            is Expr.Sum -> validateDepth(expr.items, next)
            is Expr.Record -> expr.fields.values.forEach { validateDepth(it, next) }
            is Expr.Items -> expr.items.forEach { validateDepth(it, next) }
            is Expr.Binary -> {
                validateDepth(expr.left, next)
                validateDepth(expr.right, next)
            }
            is Expr.Let -> {
                validateDepth(expr.assigned, next)
                validateDepth(expr.body, next)
            }
            is Expr.Project -> {
                validateDepth(expr.items, next)
                validateDepth(expr.body, next)
            }
            is Expr.Choose -> {
                validateDepth(expr.condition, next)
                validateDepth(expr.yes, next)
                validateDepth(expr.no, next)
            }
        }
    }
}
