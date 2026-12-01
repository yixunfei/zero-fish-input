package dev.zeroinput.program

import dev.zeroinput.program.LocalProgram.Error
import dev.zeroinput.program.LocalProgram.Input
import java.math.BigDecimal
import java.math.RoundingMode

internal sealed interface Value {
    data class Number(val decimal: BigDecimal) : Value
    data class Text(val text: String) : Value
    data class Truth(val value: Boolean) : Value
    data class Record(val fields: Map<String, Value>) : Value
    data class Items(val values: List<Value>) : Value
    data object Null : Value
}

internal class Decimals(private val budget: ProgramBudget, private val origin: Input) {
    fun literal(token: Token, negative: Boolean = false): Value.Number {
        val point = token.text.indexOf('.')
        val integral = if (point >= 0) point else token.text.length
        if (integral > 12 || point >= 0 && token.text.length - point - 1 > 6) {
            fail(Error.NUMBER_RANGE, origin, token.at)
        }
        budget.allocate(DECIMAL_ALLOCATION)
        val decimal = BigDecimal(token.text)
        return Value.Number((if (negative) decimal.negate() else decimal).stripTrailingZeros())
    }

    fun negate(value: Value, at: Int): Value.Number {
        budget.allocate(DECIMAL_ALLOCATION)
        return Value.Number(requireNumber(value, at).negate())
    }

    fun operation(op: TokenKind, left: Value, right: Value, at: Int): Value.Number {
        val a = requireNumber(left, at)
        val b = requireNumber(right, at)
        val result = calculate(op, a, b, at)
        return Value.Number(result)
    }

    fun requireNumber(value: Value, at: Int): BigDecimal =
        (value as? Value.Number)?.decimal ?: fail(Error.TYPE_MISMATCH, origin, at)

    fun calculate(op: TokenKind, a: BigDecimal, b: BigDecimal, at: Int): BigDecimal {
        budget.work()
        // Both operands are bounded before this operation, so even a rejected intermediate is small.
        budget.allocate(DECIMAL_ALLOCATION)
        val result = when (op) {
            TokenKind.PLUS -> a.add(b)
            TokenKind.MINUS -> a.subtract(b)
            TokenKind.STAR -> a.multiply(b)
            TokenKind.SLASH -> {
                if (b.signum() == 0) fail(Error.DIVISION_BY_ZERO, origin, at)
                a.divide(b, 6, RoundingMode.HALF_EVEN)
            }
            else -> error("Invalid decimal operator")
        }.stripTrailingZeros()
        if (result.precision() - result.scale() > 12 || result.scale() > 6) fail(Error.NUMBER_RANGE, origin, at)
        return result
    }

    private companion object {
        const val DECIMAL_ALLOCATION = 256
    }
}
