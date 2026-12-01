package dev.zeroinput.program

import dev.zeroinput.program.LocalProgram.Error
import dev.zeroinput.program.LocalProgram.Input
import dev.zeroinput.program.TokenKind.*
import java.math.BigDecimal

internal class Interpreter(private val input: Value, private val budget: ProgramBudget) {
    private data class Binding(val name: String, val value: Value, val outer: Binding?)
    private data class Keyed(val item: Value, val key: Value)

    private val decimals = Decimals(budget, Input.SOURCE)

    fun evaluate(tree: Expr): Value = evaluate(tree, null)

    private fun evaluate(tree: Expr, scope: Binding?): Value {
        budget.work()
        return when (tree) {
            is Expr.Literal -> tree.value
            is Expr.Variable -> lookup(tree, scope)
            is Expr.Field -> field(tree, scope)
            is Expr.Let -> {
                val assigned = evaluate(tree.assigned, scope)
                budget.allocate(48)
                evaluate(tree.body, Binding(tree.name, assigned, scope))
            }
            is Expr.Choose -> {
                val yes = requireTruth(evaluate(tree.condition, scope), tree.at)
                evaluate(if (yes) tree.yes else tree.no, scope)
            }
            is Expr.Unary -> {
                val target = evaluate(tree.target, scope)
                if (tree.op == MINUS) decimals.negate(target, tree.at)
                else truth(!requireTruth(target, tree.at))
            }
            is Expr.Binary -> binary(tree, scope)
            is Expr.Record -> {
                budget.allocate(128 + tree.fields.size * 128)
                val fields = LinkedHashMap<String, Value>()
                tree.fields.forEach { (name, value) -> fields[name] = evaluate(value, scope) }
                Value.Record(fields)
            }
            is Expr.Items -> {
                budget.allocate(64 + tree.items.size * 8)
                Value.Items(tree.items.map { evaluate(it, scope) })
            }
            is Expr.Sum -> sum(requireItems(evaluate(tree.items, scope), tree.at), tree.at)
            is Expr.Project -> project(tree, scope)
        }
    }

    private fun lookup(tree: Expr.Variable, scope: Binding?): Value {
        var binding = scope
        while (binding != null) {
            budget.work(1 + minOf(binding.name.length, tree.name.length) / 64)
            if (binding.name == tree.name) return binding.value
            binding = binding.outer
        }
        if (tree.name == "input") return input
        fail(Error.UNKNOWN_VARIABLE, Input.SOURCE, tree.at)
    }

    private fun field(tree: Expr.Field, scope: Binding?): Value {
        val record = evaluate(tree.record, scope) as? Value.Record
            ?: fail(Error.TYPE_MISMATCH, Input.SOURCE, tree.at)
        budget.work(1 + tree.name.length / 64)
        return record.fields[tree.name] ?: fail(Error.MISSING_FIELD, Input.SOURCE, tree.at)
    }

    private fun binary(tree: Expr.Binary, scope: Binding?): Value {
        val left = evaluate(tree.left, scope)
        val right = evaluate(tree.right, scope)
        return when (tree.op) {
            EQ -> truth(equal(left, right, tree.at))
            NE -> truth(!equal(left, right, tree.at))
            LT -> truth(compare(left, right, tree.at) < 0)
            LE -> truth(compare(left, right, tree.at) <= 0)
            GT -> truth(compare(left, right, tree.at) > 0)
            GE -> truth(compare(left, right, tree.at) >= 0)
            PLUS -> {
                if (left is Value.Text && right is Value.Text) {
                    val length = left.text.length + right.text.length
                    budget.work(1 + length / 64)
                    budget.allocate(64 + 4 * length)
                    Value.Text(left.text + right.text)
                } else decimals.operation(tree.op, left, right, tree.at)
            }
            else -> decimals.operation(tree.op, left, right, tree.at)
        }
    }

    private fun equal(a: Value, b: Value, at: Int): Boolean {
        if (a is Value.Record || a is Value.Items || b is Value.Record || b is Value.Items) {
            fail(Error.TYPE_MISMATCH, Input.SOURCE, at)
        }
        return when {
            a is Value.Text && b is Value.Text -> compare(a, b, at) == 0
            a is Value.Number && b is Value.Number -> compare(a, b, at) == 0
            else -> a == b
        }
    }

    private fun compare(a: Value, b: Value, at: Int): Int = when {
        a is Value.Number && b is Value.Number -> a.decimal.compareTo(b.decimal)
        a is Value.Text && b is Value.Text -> {
            budget.work(minOf(a.text.length, b.text.length) / 64)
            a.text.compareTo(b.text)
        }
        else -> fail(Error.TYPE_MISMATCH, Input.SOURCE, at)
    }

    private fun truth(value: Boolean): Value.Truth {
        budget.allocate(24)
        return Value.Truth(value)
    }

    private fun requireTruth(value: Value, at: Int): Boolean =
        (value as? Value.Truth)?.value ?: fail(Error.TYPE_MISMATCH, Input.SOURCE, at)

    private fun requireItems(value: Value, at: Int): List<Value> =
        (value as? Value.Items)?.values ?: fail(Error.TYPE_MISMATCH, Input.SOURCE, at)

    private fun sum(items: List<Value>, at: Int): Value.Number {
        var total = BigDecimal.ZERO
        for (value in items) total = decimals.calculate(PLUS, total, decimals.requireNumber(value, at), at)
        budget.allocate(24)
        return Value.Number(total)
    }

    private fun project(tree: Expr.Project, scope: Binding?): Value.Items {
        val items = requireItems(evaluate(tree.items, scope), tree.at)
        if (tree.op == Projection.SORT) return sort(tree, scope, items)
        budget.allocate(64 + items.size * 8)
        val result = ArrayList<Value>(items.size)
        for (item in items) {
            val value = projection(tree, scope, item)
            if (tree.op == Projection.MAP) result.add(value)
            else if (requireTruth(value, tree.at)) result.add(item)
        }
        return Value.Items(result)
    }

    private fun sort(tree: Expr.Project, scope: Binding?, items: List<Value>): Value.Items {
        if (items.isEmpty()) return Value.Items(items)
        val log = 32 - Integer.numberOfLeadingZeros(items.size - 1)
        budget.work(items.size * log)
        budget.allocate(128 + items.size * 64)
        val keyed = ArrayList<Keyed>(items.size)
        for (item in items) {
            val key = projection(tree, scope, item)
            val first = keyed.firstOrNull()?.key ?: key
            if (!(key is Value.Number && first is Value.Number || key is Value.Text && first is Value.Text)) {
                fail(Error.TYPE_MISMATCH, Input.SOURCE, tree.at)
            }
            keyed.add(Keyed(item, key))
        }
        keyed.sortWith { a, b ->
            budget.work()
            compare(a.key, b.key, tree.at)
        }
        return Value.Items(keyed.map { it.item })
    }

    private fun projection(tree: Expr.Project, scope: Binding?, item: Value): Value {
        budget.allocate(48)
        return evaluate(tree.body, Binding(tree.name, item, scope))
    }
}
