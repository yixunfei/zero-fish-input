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

    @Test fun unexpectedRedirectsCannotTriggerAnotherRequest() {
        val cache = "/api/resolve-cache/models/${source.repository}/${source.revision}/${file.name}"
        val cdn = "https://us.aws.cdn.hf.co/xet-bridge-us/public-fixture"
        for (locations in listOf(
            emptyList(), listOf(cache, cache), listOf(cache.replace(source.revision, "0".repeat(40))),
            listOf(cache.replace(file.name, "model.int8.onnx")), listOf(cache.replace(source.repository, "other/model")),
            listOf("http://huggingface.co$cache"), listOf("https://huggingface.co.example.org$cache"),
            listOf(cdn.replace("https://", "https://name@")), listOf(cdn.replace(".co/", ".co:8443/")),
            listOf(cdn.replace("xet-bridge-us", "other")), listOf("$cdn#fragment"),
        )) {
            var requests = 0
            val transport = LocalModelDownloadTransport { _, _, _, _ ->
                requests++
                LocalModelRangeReply(307, 0, ByteArray(0).inputStream(), locations = locations)
            }
            assertThrows(UnverifiedModelResponse::class.java) {
                transport.open(source, file, LocalModelTransfer()).use { it.read() }
            }
            assertEquals(1, requests)
        }
    }

    @Test fun approvedCacheCanReachTheCdnButTheCdnCannotRedirectAgain() {
        val cache = "https://huggingface.co/api/resolve-cache/models/${source.repository}/${source.revision}/${file.name}"
        val cdn = "https://us.aws.cdn.hf.co/xet-bridge-us/public-fixture?range=0-3"
        val addresses = mutableListOf<String>()
        val transport = LocalModelDownloadTransport { address, _, _, _ ->
            addresses += address
            val next = if (addresses.size == 1) cache else cdn
            LocalModelRangeReply(302, 0, ByteArray(0).inputStream(), locations = listOf(next))
        }
        assertThrows(UnverifiedModelResponse::class.java) {
            transport.open(source, file, LocalModelTransfer()).use { it.read() }
        }
        assertEquals(listOf(source.url(file).toString(), cache, cdn), addresses)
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

    @Test fun sourceTimeoutIsDistinctFromUnreachableAndNeverCarriesNetworkDetails() {
        val connecting = LocalModelDownloadTransport { _, _, _, _ -> throw java.net.SocketTimeoutException("fixture") }
        val reading = LocalModelDownloadTransport { _, _, _, _ ->
            LocalModelRangeReply(206, 4, object : java.io.InputStream() {
                override fun read(): Int = throw java.io.InterruptedIOException("fixture")
            }, ranges = listOf("bytes 0-3/4"))
        }
        for (transport in listOf(connecting, reading)) {
            val timeout = assertThrows(ModelSourceTimeout::class.java) {
                transport.open(source, file, LocalModelTransfer()).use { it.read() }
            }
            assertEquals(null, timeout.cause)
            assertTrue("fixture" !in timeout.message.orEmpty())
        }
        val offline = LocalModelDownloadTransport { _, _, _, _ -> throw java.net.UnknownHostException("fixture") }
        assertThrows(ModelSourceUnavailable::class.java) {
            offline.open(source, file, LocalModelTransfer()).use { it.read() }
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
