package dev.zeroinput.ime.core

import dev.zeroinput.ime.core.stego.*
import org.junit.Assert.*
import org.junit.Test

class LanguageMappingTest {
    private val digits = LanguageMapping(listOf("0", "1", "2", "3"))
    private val tags = LanguageMapping((0xe0061..0xe0064).map { String(Character.toChars(it)) })

    @Test fun allByteValuesAndExactCoverRoundTripAcrossIndependentDictionaries() {
        val bytes = ByteArray(256) { it.toByte() }
        val cover = "鱼🐟：[]"
        for (mapping in listOf(digits, tags, LanguageMapping(listOf("(o)", "(O)", "(^)", "(_)")))) {
            val encoded = mapping.encode(cover, bytes)
            val canonical = LanguageMapping.standard(encoded, listOf(LanguageMapping(mapping.tokens)))
            val decoded = StegoCarrierCodec.decode(canonical)
            assertEquals(cover, decoded.cover)
            assertArrayEquals(bytes, decoded.envelope)
        }
    }

    @Test fun coverlessFrameContainsOnlyMappedBytesAfterItsHeader() {
        val bytes = byteArrayOf(0x1b, 0)
        val mapped = digits.encode("", bytes)
        assertTrue(mapped.substringBefore(']').endsWith(":0"))
        assertEquals("01230000", mapped.substringAfter(']'))
        val frame = StegoCarrierCodec.decode(LanguageMapping.standard(mapped, listOf(tags, digits)))
        assertEquals(digits.binding, frame.cover)
        assertArrayEquals(bytes, frame.envelope)
        assertThrows(StegoFormatFailure::class.java) { LanguageMapping.standard(mapped.replace(":0]", ":00]"), listOf(digits)) }
    }

    @Test fun incompleteUnknownOversizeAndAmbiguousInputIsRejected() {
        val text = digits.encode("public", byteArrayOf(7))
        for (bad in listOf(text.dropLast(1), text + "?", text.replace(":6]", ":06]"), text + "0".repeat(8192))) {
            assertThrows(StegoFormatFailure::class.java) { LanguageMapping.standard(bad, listOf(digits)) }
        }
        assertThrows(StegoFormatFailure::class.java) { LanguageMapping.standard(text, listOf(tags)) }
        assertThrows(StegoFormatFailure::class.java) { tags.encode("x", ByteArray(2372)) }
        for (tokens in listOf(listOf("a", "a", "b", "c"), listOf("a", "abc", "b", "c"),
            listOf("a", " ", "b", "c"), listOf("a", "\uD800", "b", "c"))) {
            assertThrows(IllegalArgumentException::class.java) { LanguageMapping(tokens) }
        }
    }
}
