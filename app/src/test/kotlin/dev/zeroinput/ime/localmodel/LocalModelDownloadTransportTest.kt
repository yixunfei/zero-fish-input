package dev.zeroinput.ime.localmodel

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

class LocalModelDownloadTransportTest {
    private val source = checkNotNull(LocalModelCatalog.entries.first().source)
    private val file = LocalModelFile("tokens.txt", 4, "0".repeat(64))
    private val bytes = byteArrayOf(1, 2, 3, 4)

    @Test fun pinnedCacheRedirectPreservesTheExactPublicRange() {
        val first = source.url(file).toString()
        val cache = "/api/resolve-cache/models/${source.repository}/${source.revision}/${file.name}"
        val addresses = mutableListOf<String>()
        val transport = LocalModelDownloadTransport { address, from, until, _ ->
            addresses += address
            assertEquals(0L, from)
            assertEquals(4L, until)
            if (address == first) LocalModelRangeReply(307, 0, ByteArray(0).inputStream(), locations = listOf(cache))
            else reply(206, "bytes 0-3/4")
        }
        assertArrayEquals(bytes, transport.open(source, file, LocalModelTransfer()).use { it.readBytes() })
        assertEquals(listOf(first, "https://huggingface.co$cache"), addresses)
    }

    @Test fun conflictingOrIncorrectRangeMetadataNeverExposesBytes() {
        for (response in listOf(
            reply(206, "bytes 0-3/5"),
            reply(206, "bytes 0-3/5", "bytes 0-3/4"),
            reply(206, "bytes 0-3/4", encodings = listOf("gzip", "identity")),
            reply(200, "bytes 0-3/4"),
        )) {
            val transport = LocalModelDownloadTransport { _, _, _, _ -> response }
            assertThrows(UnverifiedModelResponse::class.java) {
                transport.open(source, file, LocalModelTransfer()).use { it.read() }
            }
        }
    }

    @Test fun anIndividualCallIsBoundedByTheRemainingTransferTime() {
        var now = 0L
        val transfer = LocalModelTransfer { now }
        val limit = TimeUnit.SECONDS.toNanos(75)
        assertEquals(limit, transfer.remainingCallTime(limit))
        now = TimeUnit.MINUTES.toNanos(45) - TimeUnit.SECONDS.toNanos(2)
        assertEquals(TimeUnit.SECONDS.toNanos(2), transfer.remainingCallTime(limit))
        now += TimeUnit.SECONDS.toNanos(2)
        assertThrows(CancellationException::class.java) { transfer.remainingCallTime(limit) }
        assertTrue(transfer.hasTimedOut())
    }

    private fun reply(code: Int, vararg ranges: String, encodings: List<String> = emptyList()) =
        LocalModelRangeReply(code, 4, bytes.inputStream(), ranges = ranges.toList(), encodings = encodings)
}
