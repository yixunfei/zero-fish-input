package dev.zeroinput.ime.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactKeyboardLayoutTest {
    @Test fun malformedLetterShapeFallsBackWithoutDroppingKeys() {
        val source = listOf(
            List(10) { key("a$it") },
            listOf(key("middle")),
            emptyList(),
            List(6) { key("control$it") },
        )

        val result = CompactKeyboardLayout.rows(source)

        assertTrue(result.size <= 3)
        assertEquals(source.flatten(), result.flatten())
    }

    @Test fun emptyRowsDoNotCreateAZeroSizedChunk() {
        assertTrue(CompactKeyboardLayout.rows(List(4) { emptyList() }).isEmpty())
    }

    private fun key(value: String) = KeySpec(value, value, KeyboardAction.Text(value))
}
