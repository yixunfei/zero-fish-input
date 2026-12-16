package dev.zeroinput.engine.rime

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class XzDictionaryReaderTest {
    private val data = "公开词表\tni hao\t100\n".repeat(200).toByteArray()
    private fun archive(options: LZMA2Options = LZMA2Options(6)): ByteArray = ByteArrayOutputStream().also {
        XZOutputStream(it, options).use { stream -> stream.write(data) }
    }.toByteArray()
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
    private fun spec(bytes: ByteArray) = XzDictionaryReader.Spec(data.size.toLong(), hash(data), bytes.size.toLong(), hash(bytes))

    @Test fun restoresExactOriginalBytes() {
        val archive = archive()
        val output = ByteArrayOutputStream()
        XzDictionaryReader.copy(archive.inputStream(), output, spec(archive))
        assertArrayEquals(data, output.toByteArray())
    }

    @Test fun rejectsTruncationCorruptionTrailingStreamsAndWrongLengths() {
        val archive = archive()
        val damaged = archive.copyOf().apply { this[size / 2] = (this[size / 2].toInt() xor 4).toByte() }
        for (input in listOf(archive.copyOf(archive.size - 5), damaged, archive + archive)) {
            assertThrows(Exception::class.java) {
                XzDictionaryReader.copy(input.inputStream(), ByteArrayOutputStream(), spec(archive))
            }
        }
        for (invalid in listOf(spec(archive).copy(bytes = 1), spec(archive).copy(archiveBytes = 1),
            spec(archive).copy(sha256 = "0".repeat(64)), spec(archive).copy(archiveSha256 = "0".repeat(64)))) {
            assertThrows(Exception::class.java) {
                XzDictionaryReader.copy(archive.inputStream(), ByteArrayOutputStream(), invalid)
            }
        }
    }

    @Test fun rejectsMalformedHashMetadataAndRetainsLargeDefaultBudget() {
        val archive = archive()
        for (invalid in listOf(spec(archive).copy(sha256 = "not-hex"),
            spec(archive).copy(archiveSha256 = "0".repeat(63)))) {
            assertThrows(IllegalArgumentException::class.java) {
                XzDictionaryReader.copy(archive.inputStream(), ByteArrayOutputStream(), invalid)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            XzDictionaryReader.copy(archive.inputStream(), ByteArrayOutputStream(),
                spec(archive).copy(bytes = 100_000_001))
        }
        assertThrows(IllegalArgumentException::class.java) {
            XzDictionaryReader.copy(archive.inputStream(), ByteArrayOutputStream(),
                spec(archive).copy(archiveBytes = 50_000_001))
        }
    }

    @Test fun readingMapRestoresOriginalRowsAndRejectsUnknownReadingsAndTruncation() {
        val mapping = byteArrayOf(0, 1, 0x4e, 0x2d, 5) + "zhong".toByteArray()
        val output = ByteArrayOutputStream()
        ReadingMapDecoder.copy((mapping + "\u0000...\n中\t1\n".toByteArray()).inputStream(), output)
        assertArrayEquals("...\n中\tzhong\t1\n".toByteArray(), output.toByteArray())
        for (bad in listOf("中\t1", "文\t1\n", "a".repeat(9000))) {
            assertThrows(Exception::class.java) {
                ReadingMapDecoder.copy((mapping + bad.toByteArray()).inputStream(), ByteArrayOutputStream())
            }
        }
    }

    @Test fun readingMapPreservesSplitCharactersAndMaximumRowsAcrossShortReads() {
        val header = byteArrayOf(0, 1, 0x4e, 0x2d, 5) + "zhong".toByteArray()
        val longRow = "x".repeat(8190) + "\n"
        val payload = header + ("中中\t01\n\u0000$longRow\u0000\n中\t7\n").repeat(10).toByteArray()
        val expected = ("中中\tzhong zhong\t01\n$longRow\n中\tzhong\t7\n").repeat(10).toByteArray()
        for (blockSize in listOf(1, 7, 8191, 8192, 65536)) {
            val input = object : ByteArrayInputStream(payload) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    super.read(buffer, offset, minOf(length, blockSize))
                override fun available() = 0
            }
            val output = ByteArrayOutputStream()
            ReadingMapDecoder.copy(input, output)
            assertArrayEquals(expected, output.toByteArray())
        }
    }

    @Test fun readingMapRejectsOversizedAndIncompleteRowsAfterValidRows() {
        val prefix = byteArrayOf(0, 0) + "\u0000header\n".toByteArray()
        for (tail in listOf("\u0000" + "x".repeat(8191) + "\n", "\u0000missing newline", "\n", "\t1\n")) {
            assertThrows(IllegalArgumentException::class.java) {
                ReadingMapDecoder.copy((prefix + tail.toByteArray()).inputStream(), ByteArrayOutputStream())
            }
        }
    }

    @Test fun rejectsExcessiveDecoderMemoryAndCancellation() {
        // Fixed public fixture advertising a 32 MiB dictionary; do not allocate a large encoder in tests.
        val largeDictionary = java.util.Base64.getDecoder().decode(
            "/Td6WFoAAATm1rRGAgAhARoAAADMkDPpAQAFcHVibGljAAAArH0eceUI8yYAAR4GwS+kHR+2830BAAAAAARZWg==")
        assertThrows(org.tukaani.xz.MemoryLimitException::class.java) {
            XzDictionaryReader.copy(largeDictionary.inputStream(), ByteArrayOutputStream(), spec(largeDictionary))
        }
        val archive = archive()
        Thread.currentThread().interrupt()
        try {
            assertThrows(CancellationException::class.java) {
                XzDictionaryReader.copy(archive.inputStream(), ByteArrayOutputStream(), spec(archive))
            }
        } finally { Thread.interrupted() }
    }
}
