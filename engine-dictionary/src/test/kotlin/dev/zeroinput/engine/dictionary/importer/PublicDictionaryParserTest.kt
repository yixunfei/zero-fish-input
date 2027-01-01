package dev.zeroinput.engine.dictionary.importer

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CancellationException

class PublicDictionaryParserTest {
    @Test fun onlyOneBomAtTheStartOfAFileCanPrefixTheHeader() {
        val data = "---\nname: fixture\n...\n词\tci\t1\n"
        val expected = parse(data)
        assertEquals(expected, parse("\uFEFF$data"))
        for (prefix in listOf("\uFEFF\uFEFF", "\n\uFEFF", " \uFEFF")) {
            assertThrows(IllegalArgumentException::class.java) { parse(prefix + data) }
        }
        val malformed = "\uFEFF$data".toByteArray() + byteArrayOf(0xc0.toByte())
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            RimeTextDictionaryParser().parse(malformed.inputStream()) {}
        }
    }

    @Test fun interruptionInLeadingCommentsOrAfterAnEntryLeavesMostCommentsUnread() {
        val data = "---\nname: fixture\n...\n词\tci\t1\n"
        val comments = "# comment\n\n".repeat(4096)
        for (leading in listOf(true, false)) {
            val bytes = (if (leading) comments + data else data + comments).toByteArray()
            val input = object : ByteArrayInputStream(bytes) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    super.read(buffer, offset, length).also {
                        if (leading) Thread.currentThread().interrupt()
                    }
            }
            var emitted = 0
            try {
                assertThrows(CancellationException::class.java) {
                    RimeTextDictionaryParser().parse(input) {
                        emitted++
                        Thread.currentThread().interrupt()
                    }
                }
                assertTrue(Thread.currentThread().isInterrupted)
            } finally {
                Thread.interrupted()
            }
            assertEquals(if (leading) 0 else 1, emitted)
            assertTrue(input.available() > bytes.size / 2)
        }
    }

    @Test fun ordinaryWeightsCheckTheExactDecimalRangeBeforeTruncating() {
        fun weight(raw: String) = parse("---\nname: fixture\n...\n词\tci\t$raw\n").single().weight
        for ((raw, expected) in mapOf("0" to 0L, "1.99999999999999999" to 1L, "1e-2" to 0L,
            "2.147483647e9" to 2147483647L, "2147483647" to 2147483647L, "1.99" to 1L)) {
            assertEquals(expected, weight(raw))
        }
        for (raw in listOf("-1e-400", "2147483647.00000001", "2147483648", "1e999999999", "0".repeat(65))) {
            assertThrows(IllegalArgumentException::class.java) { weight(raw) }
        }
    }

    @Test fun percentagesTruncateOnlyAfterExactDecimalScaling() {
        fun weight(value: String): Long {
            val rows = mutableListOf<PublicDictionaryEntry>()
            RimeTextDictionaryParser().parse("---\nname: fixture\n...\n词\tci\t$value\n".byteInputStream(), rows::add)
            return rows.single().weight
        }
        for ((raw, expected) in mapOf("0.29%" to 29L, "1.15%" to 115L, "2.30%" to 230L, "100%" to 10000L,
            "0%" to 0L, "0.299%" to 29L, "21474836.47%" to Int.MAX_VALUE.toLong(), "1.99" to 1L)) {
            assertEquals(expected, weight(raw))
        }
        for (invalid in listOf("-1%", "21474836.48%", "1e999999999%", "1e-999999999%", "0".repeat(128) + "%"))
            assertThrows(IllegalArgumentException::class.java) { weight(invalid) }
    }

    @Test fun cellRecordTruncationUsesTheExistingBoundedFormatFailure() {
        val bytes = java.nio.ByteBuffer.allocate(0x2628 + 14).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x1540)
            put(byteArrayOf(0x44, 0x43, 0x53, 1))
            position(0x1540)
            putInt(720)
            repeat(720) { index ->
                putShort(index.toShort())
                val text = (if (index == 719) "hao" else "a").toByteArray(Charsets.UTF_16LE)
                putShort(text.size.toShort()); put(text)
            }
            assertEquals(0x2628, position())
            for (value in listOf(1, 2, 0, 2, '你'.code, 2, 1)) putShort(value.toShort())
        }.array()
        val parser = CellDictionaryParser(CellDictionaryParser.Source.QQ)
        val rows = mutableListOf<PublicDictionaryEntry>()
        parser.parse(bytes.inputStream(), rows::add)
        assertEquals(listOf(PublicDictionaryEntry("你", "a", 1)), rows)
        for (removed in 1..13) assertThrows(IllegalArgumentException::class.java) {
            parser.parse(bytes.copyOf(bytes.size - removed).inputStream()) {}
        }
    }

    @Test(timeout = 1000) fun zeroProgressCellStreamFailsWithoutSpinning() {
        val input = object : java.io.InputStream() {
            override fun read() = 0
            override fun read(bytes: ByteArray, offset: Int, length: Int) = 0
        }
        assertThrows(IllegalArgumentException::class.java) {
            CellDictionaryParser(CellDictionaryParser.Source.QQ).parse(input) {}
        }
    }

    @Test fun tonesAndUmlautsNormalizeWithoutChangingWords() {
        val entries = parse("---\nname: fixture\n...\n女儿\tnǚ ér\t42\n")
        assertEquals(PublicDictionaryEntry("女儿", "nv er", 42), entries.single())
    }

    @Test fun missingReadingsRemainAvailableForPublicRimeCompletion() {
        assertEquals("", parse("---\nname: fixture\n...\n测试\t\t3\n").single().reading)
    }

    @Test fun declaredColumnOrderIsRespected() {
        assertEquals(PublicDictionaryEntry("测试", "ce shi", 12),
            parse("---\ncolumns: [code, text, weight]\n...\nce shi\t测试\t12\n").single())
    }

    @Test fun onlyAnAbsentColumnsKeyUsesTheDefaultOrder() {
        fun source(header: String) = "---\nname: fixture\n$header\n...\nabc\tdef\t1\n"
        assertEquals(PublicDictionaryEntry("abc", "def", 1), parse(source("")).single())
        assertEquals(PublicDictionaryEntry("def", "abc", 1),
            parse(source("columns: [code, text, weight]")).single())
        for (value in listOf("'code, text, weight'", "{code: text}", "null", "", "false",
            "[text, code, 1]", "[text, code, code]", "[text, code, other]")) {
            assertThrows(IllegalArgumentException::class.java) {
                RimeTextDictionaryParser().parse(source("columns: $value").byteInputStream()) {
                    fail("Invalid column declarations must fail before emitting rows")
                }
            }
        }
    }

    @Test fun unsafeYamlAndMalformedRowsFailClosed() {
        for (source in listOf(
            "---\n!!java.lang.ProcessBuilder {}\n...\na\ta\t1\n",
            "---\nname: one\nname: two\n...\na\ta\t1\n",
            "---\nname: a\n...\na\ta\tNaN\n",
            "---\nname: a\n...\na\ta\t-1\n",
            "---\nname: a\n...\n" + "a".repeat(9000),
            "---\nname: a\n...\n",
        )) assertThrows(Exception::class.java) { parse(source) }
    }

    @Test fun invalidUtf8DoesNotBecomeReplacementText() {
        val bytes = "---\nname: a\n...\n".toByteArray() + byteArrayOf(0xc0.toByte(), 0xaf.toByte())
        assertThrows(Exception::class.java) { RimeTextDictionaryParser().parse(ByteArrayInputStream(bytes)) {} }
    }

    @Test fun truncatedCellDictionaryIsRejected() {
        assertThrows(Exception::class.java) {
            CellDictionaryParser(CellDictionaryParser.Source.QQ).parse(ByteArrayInputStream(ByteArray(12))) {}
        }
    }

    @Test fun verifiedLocalPublicSampleParsesAllRowsWhenProvided() {
        val path = System.getProperty("dictionary.sample") ?: return
        val entries = ArrayList<PublicDictionaryEntry>()
        File(path).inputStream().use { CellDictionaryParser(CellDictionaryParser.Source.QQ).parse(it, entries::add) }
        assertEquals(66418, entries.size)
        assertTrue(entries.all { it.reading.isNotEmpty() })
    }

    @Test fun sogouPublicSampleParsesWhenProvided() {
        val path = System.getProperty("dictionary.sogouSample") ?: return
        var count = 0
        File(path).inputStream().use { CellDictionaryParser(CellDictionaryParser.Source.SOGOU).parse(it) { count++ } }
        assertTrue(count > 100)
    }

    private fun parse(source: String): List<PublicDictionaryEntry> = buildList {
        RimeTextDictionaryParser().parse(source.byteInputStream(), ::add)
    }
}
