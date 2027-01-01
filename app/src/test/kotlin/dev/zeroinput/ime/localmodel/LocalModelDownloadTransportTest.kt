package dev.zeroinput.ime.localmodel

import dev.zeroinput.ime.download.GitHubRoute
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

class LocalModelDownloadTransportTest {
    private val source = checkNotNull(LocalModelCatalog.entries.first().source)
    private val file = LocalModelFile("tokens.txt", 4, "0".repeat(64))
    private val bytes = byteArrayOf(1, 2, 3, 4)

    @Test fun resumingPinsTheRequestedStartAndRejectsFullOrOverlappingResponses() {
        val origin = source.url(file).toString()
        for (range in listOf("bytes 0-3/4", "bytes 1-3/4", "bytes 2-3/5")) {
            val transport = LocalModelDownloadTransport { address, from, until, _ ->
                assertEquals(origin, address)
                assertEquals(2L, from)
                assertEquals(4L, until)
                LocalModelRangeReply(206, 2, bytes.inputStream(), ranges = listOf(range))
            }
            assertThrows(UnverifiedModelResponse::class.java) {
                transport.open(source, file, LocalModelTransfer(), 2).use { it.read() }
            }
        }
        val transport = LocalModelDownloadTransport { _, _, _, _ -> reply(200) }
        assertThrows(UnverifiedModelResponse::class.java) {
            transport.open(source, file, LocalModelTransfer(), 2).use { it.read() }
        }
        for (offset in listOf(-1L, 4L, 5L)) assertThrows(IllegalArgumentException::class.java) {
            transport.open(source, file, LocalModelTransfer(), offset)
        }
    }

    @Test fun relayChoiceAppliesOnlyToThisTransferAndNeverAcceptsARedirect() {
        for (route in GitHubRoute.entries.filter { it.relay != null }) {
            val seen = mutableListOf<String>()
            val transport = LocalModelDownloadTransport { address, _, _, _ ->
                seen += address
                if (seen.size == 1) redirectTo(cdnFile) else reply(200)
            }
            assertThrows(UnverifiedModelResponse::class.java) {
                transport.open(source, file, LocalModelTransfer(), route = route).use { it.read() }
            }
            assertArrayEquals(bytes, transport.open(source, file, LocalModelTransfer()).use { it.readBytes() })
            assertEquals(listOf("https://${route.relay}/${source.url(file)}", source.url(file).toString()), seen)
            for (voice in LocalModelCatalog.speech) {
                if (voice.release.id == SpeechModels.VOX) {
                    assertEquals(null, voice.source)
                    assertEquals(false, voice.openForDownloads)
                    continue
                }
                val voiceSource = checkNotNull(voice.source)
                val spec = voice.release.files.first()
                if (voice.release.id == SpeechModels.TINY) {
                    val directOnly = LocalModelDownloadTransport { _, _, _, _ -> error("Unexpected relay request") }
                    assertThrows(UnverifiedModelResponse::class.java) {
                        directOnly.open(voiceSource, spec, LocalModelTransfer(), route = route).use { it.read() }
                    }
                    continue
                }
                val viaRelay = LocalModelDownloadTransport { address, _, _, _ ->
                    assertEquals("https://${route.relay}/${voiceSource.url(spec)}", address)
                    redirectTo(cdnFile)
                }
                assertThrows(UnverifiedModelResponse::class.java) {
                    viaRelay.open(voiceSource, spec, LocalModelTransfer(), route = route).use { it.read() }
                }
            }
        }
    }

    private val project = checkNotNull(LocalModelCatalog.entries.single { it.release.id == "qwen3-1-7b" }.source)
    private val cdnFile = "https://release-assets.githubusercontent.com/github-production-release-asset/" +
        "1358954728/aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa?sig=public"
    private val epoch = Instant.parse("2026-12-13T12:00:00Z")
    private val asset = "$cdnFile&se=2026-12-13T12%3A03%3A30Z"
    private val initial = 1024 * 1024
    private val chunk = 8 * initial
    private val large = LocalModelFile("test.gguf", 4L * chunk + 1, "0".repeat(64))

    private fun redirectTo(url: String) =
        LocalModelRangeReply(302, 0, byteArrayOf().inputStream(), locations = listOf(url))

    private fun range(from: Long, until: Long) = LocalModelRangeReply(
        206, until - from, ByteArray((until - from).toInt()).inputStream(),
        ranges = listOf("bytes $from-${until - 1}/${large.bytes}"),
    )

    @Test fun projectRangesAdaptToCompletedReadsAndRestartSmallAtTheExactResumeOffset() {
        val start = 19L
        val sizes = listOf(1, 1, 2, 4, 8, 8, 1, 1, 2, 4)
        val seconds = listOf(1, 1, 1, 1, 1, 25, 12, 1, 1, 1)
        var now = 0L
        var next = start
        var count = 0
        val transport = LocalModelDownloadTransport(nanoTime = { now }, utcNow = { epoch }) { address, from, until, _ ->
            if (address != asset) return@LocalModelDownloadTransport redirectTo(asset)
            assertEquals(next, from)
            assertEquals(minOf(large.bytes, from + sizes[count] * initial), until)
            next = until
            now += TimeUnit.SECONDS.toNanos(seconds[count++].toLong())
            range(from, until)
        }
        transport.open(project, large, LocalModelTransfer(), start).use { input ->
            val buffer = ByteArray(47 * 1024)
            var received = start
            while (true) {
                val bytes = input.read(buffer)
                if (bytes == -1) break
                received += bytes
            }
            assertEquals(large.bytes, received)
            assertEquals(sizes.size, count)
        }
        next = large.bytes - 2 * initial
        count = 0
        transport.open(project, large, LocalModelTransfer(), next).use { assertEquals(initial, it.read(ByteArray(chunk))) }
    }

    @Test fun midSizeFilesShrinkOnSlowLinksAndGrowAgainWithoutSkippingOrRepeatingBytes() {
        for (route in GitHubRoute.entries) {
            val unit = initial / 4
            val blocks = if (route == GitHubRoute.DIRECT) listOf(4, 2, 1, 1, 2, 4) else listOf(2, 1, 1, 1, 2, 4)
            val start = 47L
            val spec = large.copy(bytes = start + blocks.sum() * unit)
            var now = 0L
            var next = start
            var index = 0
            val transport = LocalModelDownloadTransport(nanoTime = { now }) { address, from, until, _ ->
                assertEquals(route.address(project.url(spec).toString()), address)
                assertEquals(next, from)
                assertEquals(blocks[index] * unit.toLong(), until - from)
                next = until
                now += TimeUnit.SECONDS.toNanos(if (index++ < 3) 30L else 2L)
                LocalModelRangeReply(206, until - from, ByteArray((until - from).toInt()).inputStream(),
                    ranges = listOf("bytes $from-${until - 1}/${spec.bytes}"))
            }
            transport.open(project, spec, LocalModelTransfer(), start, route).use {
                assertEquals(spec.bytes - start, it.copyTo(java.io.OutputStream.nullOutputStream()))
            }
            assertEquals(blocks.size, index)
        }
    }

    @Test fun relayRejectsIgnoredRangeForPartialDecoderWithoutRetry() {
        val spec = large.copy(bytes = 3L * initial)
        var calls = 0
        val transport = LocalModelDownloadTransport { _, from, until, _ ->
            calls++
            assertEquals(0, from)
            assertEquals(initial / 2L, until)
            LocalModelRangeReply(200, spec.bytes, ByteArray(0).inputStream())
        }
        assertThrows(UnverifiedModelResponse::class.java) {
            transport.open(project, spec, LocalModelTransfer(), route = GitHubRoute.GH_PROXY).use { it.read() }
        }
        assertEquals(1, calls)
    }

    @Test fun projectAssetIsBoundToOneOpenFileAndExpiresFromTheInitialRequest() {
        val first = project.url(large).toString()
        var now = 0L
        val calls = mutableListOf<Pair<String, Long>>()
        val transport = LocalModelDownloadTransport(nanoTime = { now }, utcNow = { epoch }) { address, from, until, _ ->
            calls += address to from
            if (address == asset) range(from, until) else redirectTo(asset)
        }
        val transfer = LocalModelTransfer()
        val buffer = ByteArray(chunk)
        transport.open(project, large, transfer).use {
            assertEquals(initial, it.read(buffer))
            now = TimeUnit.SECONDS.toNanos(119)
            assertEquals(initial, it.read(buffer))
            now = TimeUnit.MINUTES.toNanos(2)
            assertEquals(0, it.read())
            assertEquals(large.bytes - 2L * initial - 1, it.copyTo(java.io.OutputStream.nullOutputStream()))
            assertEquals(-1, it.read())
        }
        transport.open(project, large, transfer).use { assertEquals(0, it.read()) }
        val other = large.copy(name = "other.gguf")
        transport.open(project, other, transfer).use { assertEquals(0, it.read()) }
        assertEquals(listOf(
            first to 0L, asset to 0L, asset to initial.toLong(),
            first to 2L * initial, asset to 2L * initial,
            asset to 4L * initial, asset to 8L * initial, asset to 16L * initial,
            asset to 24L * initial, asset to 32L * initial,
            first to 0L, asset to 0L, project.url(other).toString() to 0L, asset to 0L,
        ), calls)
    }

    @Test fun onlyAnUnambiguousFutureExpiryAllowsReuseAndNeverBeyondThirtyMinutes() {
        val first = project.url(large).toString()
        val far = "$cdnFile&se=2026-12-13T18:00:00Z"
        val buffer = ByteArray(chunk)
        for (location in listOf(cdnFile, "$cdnFile&se=invalid", "$asset&se=2026-12-13T12:10:00Z",
            "$cdnFile&se=2026-12-13T11:59:59Z", "$cdnFile&se=2026-12-13T12:01:30Z", far)) {
            val calls = mutableListOf<String>()
            var now = 0L
            val transport = LocalModelDownloadTransport(nanoTime = { now }, utcNow = { epoch }) { address, from, until, _ ->
                calls += address
                if (address == first) redirectTo(location) else range(from, until)
            }
            transport.open(project, large, LocalModelTransfer()).use {
                assertEquals(initial, it.read(buffer))
                now = TimeUnit.MINUTES.toNanos(29)
                assertEquals(initial, it.read(buffer))
                assertEquals(if (location == far) 1 else 2, calls.count { it == first })
                now = TimeUnit.MINUTES.toNanos(30)
                assertEquals(0, it.read())
                assertEquals(first, calls[calls.size - 2])
            }
        }
    }

    @Test fun subsequentAssetRangeCannotRedirectChangeBoundsOrRetryOnFailure() {
        val first = project.url(large).toString()
        for (bad in listOf(redirectTo(asset), range(0, chunk.toLong()), reply(403))) {
            val addresses = mutableListOf<String>()
            val transport = LocalModelDownloadTransport(utcNow = { epoch }) { address, from, until, _ ->
                addresses += address
                when {
                    address == first -> redirectTo(asset)
                    from == 0L -> range(from, until)
                    else -> bad
                }
            }
            transport.open(project, large, LocalModelTransfer()).use {
                assertEquals(initial, it.read(ByteArray(chunk)))
                val error = if (bad.code == 403) ModelSourceUnavailable::class.java else UnverifiedModelResponse::class.java
                assertThrows(error) { it.read() }
            }
            assertEquals(listOf(first, asset, asset), addresses)
        }
    }

    @Test fun cancelledSpeechTransferMakesNoFurtherRequests() {
        val calls = mutableListOf<String>()
        val transport = LocalModelDownloadTransport { address, from, until, _ ->
            calls += address
            if (address == source.url(large).toString()) redirectTo(cdnFile) else range(from, until)
        }
        val transfer = LocalModelTransfer()
        transport.open(source, large, transfer).use {
            assertEquals(initial, it.read(ByteArray(chunk)))
            transfer.cancel()
            assertThrows(CancellationException::class.java) { it.read() }
        }
        assertEquals(listOf(source.url(large).toString(), cdnFile), calls)
    }

    @Test fun speechTokenRedirectPreservesTheExactPublicRange() {
        val first = source.url(file).toString()
        val addresses = mutableListOf<String>()
        val transport = LocalModelDownloadTransport { address, from, until, _ ->
            addresses += address
            assertEquals(0L, from)
            assertEquals(4L, until)
            if (address == first) LocalModelRangeReply(307, 0, ByteArray(0).inputStream(), locations = listOf(cdnFile))
            else reply(206, "bytes 0-3/4")
        }
        assertArrayEquals(bytes, transport.open(source, file, LocalModelTransfer()).use { it.readBytes() })
        assertEquals(listOf(first, cdnFile), addresses)
    }

    @Test fun unexpectedRedirectsCannotTriggerAnotherRequest() {
        for (locations in listOf(
            emptyList(), listOf(cdnFile, cdnFile), listOf("https://huggingface.co/api/resolve-cache/models/public"),
            listOf("https://us.aws.cdn.hf.co/xet-bridge-us/public-fixture"), listOf("$cdnFile#fragment"),
            listOf(cdnFile.replace("https://", "https://name@")), listOf(cdnFile.replace(".com/", ".com:8443/")),
            listOf(cdnFile.replace("1358954728", "1358954729")), listOf(cdnFile.replace("https:", "http:")),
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

    @Test fun speechAssetCannotRedirectAgain() {
        val addresses = mutableListOf<String>()
        val transport = LocalModelDownloadTransport { address, _, _, _ ->
            addresses += address
            redirectTo(cdnFile)
        }
        assertThrows(UnverifiedModelResponse::class.java) {
            transport.open(source, file, LocalModelTransfer()).use { it.read() }
        }
        assertEquals(listOf(source.url(file).toString(), cdnFile), addresses)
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
