package dev.zeroinput.ime.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LetterAlternativesTest {
    @Test fun allBottomRowKeysWorkInBothCases() {
        "zxcvbnm".zip("*#/:;!?").forEach { (letter, symbol) ->
            assertEquals(listOf(symbol.toString()), letterAlternatives(letter.toString()))
            assertEquals(listOf(symbol.toString()), letterAlternatives(letter.uppercase()))
        }
        assertEquals(listOf("#"), letterAlternatives("d"))
        assertNull(letterAlternatives("2"))
    }
}
