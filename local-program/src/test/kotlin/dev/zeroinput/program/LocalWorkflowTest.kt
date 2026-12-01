package dev.zeroinput.program

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LocalWorkflowTest {
    @Test fun computesWithNamedDependenciesAndCsvQuotedFields() {
        val template = checkNotNull(LocalWorkflow.compile("name:text\nprice:decimal", """
            kept(rows) = filter(input.rows, row => row.price > 1)
            summary(kept) = { names: map(input.kept, row => row.name), total: sum(map(input.kept, row => row.price)) }
        """.trimIndent()) { false })
        assertEquals("{\"names\":[\"A,\nquoted \\\"name\\\"\"],\"total\":4.5}".replace("\n", "\\n"),
            LocalWorkflow.run(template, "\uFEFFprice,name\r\n4.5,\"A,\nquoted \"\"name\"\"\"\r\n1,Other") { false })
        assertEquals("""{"names":["B","C"],"total":5}""",
            LocalWorkflow.run(template, "name,price\nB,2.00\nC,3") { false })
    }

    @Test fun rejectsUnknownRepeatedOrForwardBindingsAndInvalidTemplates() {
        assertNull(LocalWorkflow.compile("cost:decimal", "rows(rows) = input.rows") { false })
        assertNull(LocalWorkflow.compile("cost:decimal", "new(later) = 1\nlater() = 0") { false })
        assertNull(LocalWorkflow.compile("cost:decimal", "new(rows, rows) = input.rows") { false })
        assertNull(LocalWorkflow.compile("cost:decimal", "new() = unknown") { false })
        assertNull(LocalWorkflow.compile("cost:decimal\ncost:text", "new() = 0") { false })
        assertNull(LocalWorkflow.compile("cost:int", "new() = 0") { false })
        assertNull(LocalWorkflow.compile("cost:text", (1..9).joinToString("\n") { "s$it() = 0" }) { false })
        assertNotNull(LocalWorkflow.compile("cost:decimal", "a(rows) = input.rows\nb(rows, a) = input.a") { false })
    }

    @Test fun rejectsBadCsvShapeEncodingOrLimitsAndStopsBeforeResults() {
        val template = checkNotNull(LocalWorkflow.compile("a:text\nb:decimal", "o(rows) = input.rows") { false })
        listOf(
            "a,a\nx,1", "a,b,c\nx,1,z", "a,c\nx,1", "a,b\nx", "a,b\nx,1,z", "a,b\nx,NaN",
            "a,b\nx,1e9", "a,b\n\"x\"z,1", "a,b\n\"x,1", "a,b\nx,1\r", "a,b\n\ud800,1",
            "a,b\n" + "x,1\n".repeat(513), "a,b\n" + "x".repeat(32_768) + ",1",
        ).forEach { assertNull(LocalWorkflow.run(template, it) { false }) }
        assertNull(LocalWorkflow.run(template, "a,b\nx,1") { true })
    }
}
