package dev.zeroinput.program

import dev.zeroinput.program.LocalProgram.Error
import dev.zeroinput.program.LocalProgram.Input
import dev.zeroinput.program.LocalProgram.Mode
import dev.zeroinput.program.LocalProgram.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalProgramTest {
    @Test fun filtersMapsTotalsAndPreservesOrderOfEqualSortKeys() {
        val source = """
            let chosen = filter(input.items, item => item.quantity >= 2);
            let totals = map(chosen, item => { name: item.name, total: item.quantity * item.price });
            { items: sortBy(totals, row => row.total), amount: sum(map(totals, row => row.total)) }
        """.trimIndent()
        val data = """{"items":[{"name":"A","quantity":2,"price":4.5},{"name":"B","quantity":3,"price":1.25},
            {"name":"C","quantity":3,"price":3},{"name":"D","quantity":1,"price":0}]}"""
        assertEquals(
            Outcome.Result("""{"items":[{"name":"B","total":3.75},{"name":"A","total":9},{"name":"C","total":9}],"amount":21.75}"""),
            execute(source, data),
        )
    }

    @Test fun usesLexicalBindingsAndEvaluatesOnlyTheSelectedBranch() {
        val source = "let x = 7; [x, map([1, 2], x => x + 1), input.x, if !false then 1 + 2 * 3 else 1 / 0]"
        assertEquals(Outcome.Result("[7,[2,3],8,7]"), execute(source, """{"x":8}"""))
    }

    @Test fun validationChecksBothInputsAndLeavesValueErrorsToExecution() {
        assertEquals(Outcome.Validated, execute("1 / 0", "{}", Mode.VALIDATE))
        assertEquals(Outcome.Failed(Error.UNKNOWN_VARIABLE, Input.SOURCE, 4), execute("1 + unknown"))
        assertEquals(Outcome.Failed(Error.SYNTAX, Input.PARAMETERS, 1), execute("1", "{bare:0}", Mode.VALIDATE))
        failure(Error.SYNTAX, "eval(input)")
        failure(Error.SYNTAX, "input.items()")
        failure(Error.TYPE_MISMATCH, "filter([1], n => n)")
        failure(Error.TYPE_MISMATCH, "sortBy([1, \"a\"], n => n)")
        failure(Error.MISSING_FIELD, "input.missing")
        failure(Error.DUPLICATE_FIELD, """{name:0,"name":1}""")
    }

    @Test fun parametersRejectAmbiguousOrUnsupportedJsonForms() {
        val inputs = listOf("01", "- 1", "1e3", "[1,]", "[1 2]", """{"a":0,}""", """{"a":"\n"}true""")
        inputs.forEach { failure(Error.SYNTAX, "input", it) }
        failure(Error.DUPLICATE_FIELD, "input", """{"a":0,"\u0061":1}""")
    }

    @Test fun roundsDivisionDeterministicallyAndChecksDecimalBounds() {
        assertEquals(Outcome.Result("[0.166667,0.007812,-0.000001,999999999999.999999]"),
            execute("[1 / 6, 1 / 128, -0.000001, 999999999999.999999]"))
        failure(Error.DIVISION_BY_ZERO, "1 / 0")
        failure(Error.NUMBER_RANGE, "999999999999 + 1")
        failure(Error.NUMBER_RANGE, "0.000001 * 0.1")
        failure(Error.NUMBER_RANGE, "99999999999999999999999999999")
        failure(Error.NUMBER_RANGE, "input", "1.0000001")
    }

    @Test fun checksUtf8AndUnicodeAndEscapesJsonOutput() {
        assertEquals(Outcome.Result("\"😄🙂\\n\\\"\\\\\\u0000\""),
            execute("""input + "\uD83D\uDE42\n\"\\\u0000"""", "\"😄\""))
        assertEquals(Outcome.Failed(Error.INVALID_UNICODE, Input.SOURCE, 1), execute("\"\ud800\""))
        assertEquals(Outcome.Failed(Error.INVALID_UNICODE, Input.PARAMETERS, 0), execute("input", """"\uDE42""""))
        failure(Error.INVALID_UNICODE, """"\uD83D."""")
        failure(Error.SYNTAX, """"\u12x4"""")
        failure(Error.INPUT_SIZE, "\"" + "猫".repeat(5461) + "\"")
        val exact = "\"" + "a".repeat(LocalProgram.MAX_DATA_BYTES - 2) + "\""
        assertEquals(Outcome.Result(exact), execute("input", exact))
        failure(Error.INPUT_SIZE, "input", exact + " ")
        failure(Error.OUTPUT_SIZE, "input + input", "\"" + "😄".repeat(4096) + "\"")
    }

    @Test fun boundsNodesAndBothSyntaxAndParameterNesting() {
        fun parentheses(count: Int) = "(".repeat(count) + "0" + ")".repeat(count)
        assertEquals(Outcome.Result("0"), execute(parentheses(31)))
        failure(Error.DEPTH, parentheses(32))
        failure(Error.DEPTH, "input" + ".item".repeat(32))
        failure(Error.DEPTH, List(33) { "1" }.joinToString(" + "))
        failure(Error.DEPTH, "input", "[".repeat(32) + "null" + "]".repeat(32))
        assertEquals(Outcome.Validated, execute(List(255) { "0" }.joinToString(",", "[", "]"), "{}", Mode.VALIDATE))
        failure(Error.NODES, List(256) { "0" }.joinToString(",", "[", "]"))
        failure(Error.COLLECTION, "input", List(1025) { "0" }.joinToString(",", "[", "]"))
    }

    @Test fun chargesSortNestedProjectionsAndAllocationsBeforeGrowingTemporaries() {
        val largeList = List(1_024) { "0" }.joinToString(",", "[", "]")
        failure(Error.STEPS, "sortBy(input, n => n)", largeList)
        val mediumList = List(100) { "0" }.joinToString(",", "[", "]")
        failure(Error.STEPS, "map(input, n => map(input, m => 0))", mediumList)
        val text = "\"" + "a".repeat(15_000) + "\""
        failure(Error.MEMORY, "let a = input + input; let b = a + a; let c = b + b; c + c", text)
    }

    @Test fun countsQueueDelayInDeadlineAndChecksCancellationInsideWork() {
        val queued = ProgramBudget(0L, { false }, clock = { 1_000_000_000L })
        assertEquals(Outcome.Failed(Error.TIMEOUT), LocalProgram.execute("1", "{}", Mode.RUN, queued))
        var checks = 0
        val timing = ProgramBudget(0L, { false }, clock = { if (++checks < 120) 0L else 1_000_000_000L })
        assertEquals(Outcome.Failed(Error.TIMEOUT),
            LocalProgram.execute("input", "\"" + "a".repeat(12_000) + "\"", Mode.RUN, timing))
        checks = 0
        val cancelling = ProgramBudget(0L, { ++checks == 120 }, clock = { 0L })
        assertEquals(Outcome.Failed(Error.STOPPED),
            LocalProgram.execute("input", "\"" + "a".repeat(12_000) + "\"", Mode.RUN, cancelling))
        assertEquals(Outcome.Result("1"), execute("1"))
    }

    private fun execute(source: String, input: String = "{}", mode: Mode = Mode.RUN): Outcome =
        LocalProgram.execute(source, input, mode, System.nanoTime()) { false }

    private fun failure(category: Error, source: String, data: String = "{}") {
        val result = execute(source, data)
        assertTrue(result is Outcome.Failed)
        assertEquals(category, (result as Outcome.Failed).error)
    }
}
