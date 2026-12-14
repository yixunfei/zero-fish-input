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
        val expanded = LanguageMapping((0 until 16).map { "t${it.toString(16).padStart(2, '0')}" }, 2)
        for (mapping in listOf(digits, tags, expanded, LanguageMapping(listOf("(o)", "(O)", "(^)", "(_)")))) {
            val encoded = mapping.encode(cover, bytes)
            val canonical = LanguageMapping.standard(encoded, listOf(LanguageMapping(mapping.tokens, mapping.formatVersion)))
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

    @Test fun expandedFormatHalvesUniformPayloadSymbolsAndKeepsLegacyDecoder() {
        val bytes = ByteArray(256) { it.toByte() }
        val old = LanguageMapping(listOf("呜", "嗷", "汪", "～"))
        val expanded = LanguageMapping(listOf("汪", "嗷", "呜", "吠", "哼", "嚎", "嗥", "唔",
            "喔", "哦", "哈", "呵", "啊", "咕", "唧", "嘤"), 2)
        val dictionaries = listOf(old, expanded)

        val oldText = old.encode("", bytes)
        val newText = expanded.encode("", bytes)
        assertTrue(oldText.startsWith(LanguageMapping.START))
        assertTrue(newText.startsWith(LanguageMapping.V2_START))
        assertEquals(bytes.size * 2 * 3,
            oldText.toByteArray(Charsets.UTF_8).size - newText.toByteArray(Charsets.UTF_8).size)

        val recoveredOld = StegoCarrierCodec.decode(LanguageMapping.standard(oldText, dictionaries))
        val recoveredNew = StegoCarrierCodec.decode(LanguageMapping.standard(newText, dictionaries))
        assertArrayEquals(bytes, recoveredOld.envelope)
        assertArrayEquals(bytes, recoveredNew.envelope)
        assertThrows(MappingUnavailable::class.java) {
            LanguageMapping.standard(newText.replace("[ZIM2:", "[ZIM1:"), dictionaries)
        }
    }

    @Test fun mappingHeadersAreReservedInOrdinaryCoversForBothVersions() {
        for (marker in listOf(LanguageMapping.START, LanguageMapping.V2_START)) {
            val cover = "public ${marker}example"
            assertThrows(StegoFormatFailure::class.java) { digits.encode(cover, byteArrayOf(1)) }
            for (format in StegoTransport.entries) {
                assertThrows(StegoFormatFailure::class.java) { StegoCarrierCodec.encode(cover, byteArrayOf(1), format) }
            }
        }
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
        assertThrows(IllegalArgumentException::class.java) { LanguageMapping(listOf("a", "b", "c", "d"), 2) }
        val validExpanded = LanguageMapping((0 until 16).map { "t${it.toString(16).padStart(2, '0')}" }, 2)
        assertThrows(StegoFormatFailure::class.java) {
            LanguageMapping.standard(validExpanded.encode("", byteArrayOf(1)).dropLast(1), listOf(validExpanded))
        }
    }
}
