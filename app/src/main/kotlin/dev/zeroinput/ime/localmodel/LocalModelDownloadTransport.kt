package dev.zeroinput.ime.localmodel

import dev.zeroinput.ime.download.GitHubRoute
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.Proxy
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal enum class LocalModelLicense(val displayName: String, val assetFile: String) {
    APACHE_2("Apache-2.0", "Apache-2.0.txt"),
    FUN_ASR_1_1("FunASR Model Open Source License 1.1", "FunASR-Model-1.1.txt"),
    TINY("Apache-2.0 / MIT", "tinyasr.txt"),
    MIT("MIT", "phi-4-mini-MIT.txt"),
}

internal data class LocalModelSource(
    val revision: String,
    val license: LocalModelLicense,
    private val modelId: String? = null,
) {
    val directOnly = revision == SpeechModels.TINY_REVISION
    val repository = if (directOnly) "dkaraush/tinyasr" else "yixunfei/zero-fish-input"
    private val profile = modelId?.let { id -> NcnnModels.profiles.single { it.id == id } }

    init {
        require(when {
            directOnly -> profile == null && license == LocalModelLicense.TINY
            revision == ZIPFORMER -> profile != null && license == LocalModelLicense.APACHE_2
            else -> profile == null && license != LocalModelLicense.TINY &&
                revision in setOf(SPLIT_MODELS, QWEN_17, SMALL_MODELS)
        })
    }

    fun url(file: LocalModelFile): HttpUrl {
        if (directOnly) {
            require(file in SpeechModels.tinyFiles)
            return "https://raw.githubusercontent.com/$repository/$revision/models/${file.name}".toHttpUrl()
        }
        // Release asset names are unique. Keep names on disk stable for existing installations.
        val asset = if (profile == null) file.name else {
            require(file in profile.files)
            "$modelId-${file.name}"
        }
        return "https://github.com/$repository/releases/download/$revision/$asset".toHttpUrl()
    }

    fun allowsRedirect(current: HttpUrl, target: HttpUrl, file: LocalModelFile, hop: Int): Boolean {
        if (directOnly) return false
        if (!target.isHttps || target.port != 443 || target.username.isNotEmpty() ||
            target.password.isNotEmpty() || target.fragment != null) return false
        if (hop != 0 || current != url(file)) return false
        return target.host == "release-assets.githubusercontent.com" &&
            RELEASE_ASSET.matches(target.encodedPath)
    }

    companion object {
        const val ZIPFORMER = "resources-zipformer-20261231-v1"
        const val SPLIT_MODELS = "resources-local-gguf-20261210-v1"
        const val QWEN_17 = "resources-local-gguf-20261213-v1"
        const val SMALL_MODELS = "resources-local-models-20261214-v1"
        private val RELEASE_ASSET = Regex("/github-production-release-asset/1358954728/[a-f0-9-]{36}")
    }
}

internal class LocalModelRangeReply(
    val code: Int,
    val length: Long,
    val input: InputStream,
    val locations: List<String> = emptyList(),
    val ranges: List<String> = emptyList(),
    val encodings: List<String> = emptyList(),
) : Closeable {
    override fun close() = input.close()
}

/** Explicit requests for the approved public model files. */
internal class LocalModelDownloadTransport(
    private val nanoTime: () -> Long = System::nanoTime,
    private val utcNow: () -> Instant = Instant::now,
    private val request: (address: String, from: Long, until: Long, transfer: LocalModelTransfer) -> LocalModelRangeReply =
        PublicModelRequests()::get,
) {
    fun open(source: LocalModelSource, file: LocalModelFile, transfer: LocalModelTransfer, from: Long = 0L,
        route: GitHubRoute = GitHubRoute.DIRECT): InputStream =
        object : InputStream() {
            init { require(from in 0 until file.bytes) }
            private var offset = from
            private var until = from
            private var response: LocalModelRangeReply? = null
            private var closed = false
            // A validated GitHub asset is scoped to this open file.
            private var asset: HttpUrl? = null
            private var expires = 0L
            // Even a 3 MiB decoder can exceed one call deadline on a slow relay.
            private val initialBytes = if (route == GitHubRoute.DIRECT) INITIAL_BYTES else INITIAL_BYTES / 2
            private var rangeBytes = initialBytes
            private var rangeStart = 0L

            override fun read(): Int {
                val single = ByteArray(1)
                return if (read(single, 0, 1) == -1) -1 else single[0].toInt() and 255
            }

            override fun read(bytes: ByteArray, start: Int, count: Int): Int {
                require(start in 0..bytes.size && count in 0..bytes.size - start)
                if (closed) throw IOException("Model download is closed")
                if (count == 0) return 0
                transfer.checkActive()
                if (offset == until) {
                    finishChunk()
                    if (offset == file.bytes) {
                        asset = null
                        return -1
                    }
                    until = minOf(offset + rangeBytes, file.bytes)
                    val now = nanoTime()
                    rangeStart = now
                    if (now - expires >= 0) asset = null
                    response = requestRange(source, file, offset, until, transfer, asset, route) { verified ->
                        val lifetime = assetLifetime(verified)
                        asset = verified.takeIf { lifetime > 0 }
                        expires = now + lifetime
                    }
                }
                val input = checkNotNull(response).input
                val size = sourceIo { input.read(bytes, start, minOf(count.toLong(), until - offset).toInt()) }
                if (size <= 0) throw ModelSourceUnavailable()
                offset += size
                if (offset == until && offset < file.bytes) {
                    // Adjust only the next request. Two small ranges sample a fresh connection and its reuse.
                    val elapsed = nanoTime() - rangeStart
                    rangeBytes = when {
                        elapsed > SLOW_NANOS -> (rangeBytes / 2).coerceIn(MIN_BYTES, initialBytes)
                        elapsed < FAST_NANOS && offset - from >= 2 * initialBytes -> minOf(RANGE_BYTES, rangeBytes * 2)
                        else -> rangeBytes
                    }
                }
                return size
            }

            private fun finishChunk() {
                val stream = response?.input ?: return
                try {
                    if (sourceIo { stream.read() } != -1) throw UnverifiedModelResponse()
                } finally { closeResponse() }
            }

            private fun closeResponse() {
                try { response?.close() }
                finally {
                    transfer.disconnect()
                    response = null
                }
            }

            override fun close() {
                closed = true
                asset = null
                closeResponse()
            }
        }

    // The server still authorizes each GET. Expiry only shortens local reuse, never grants access.
    private fun assetLifetime(address: HttpUrl): Long {
        val value = address.queryParameterValues("se").singleOrNull() ?: return 0
        val expiry = try { Instant.parse(value) } catch (_: DateTimeParseException) { return 0 }
        val seconds = Duration.between(utcNow(), expiry).seconds - 90
        return TimeUnit.SECONDS.toNanos(seconds.coerceIn(0, 30 * 60L))
    }

    private fun requestRange(source: LocalModelSource, file: LocalModelFile, from: Long, until: Long,
        transfer: LocalModelTransfer, asset: HttpUrl?, route: GitHubRoute, remember: (HttpUrl) -> Unit): LocalModelRangeReply {
        if (source.directOnly && route != GitHubRoute.DIRECT) throw UnverifiedModelResponse()
        var address = asset ?: route.address(source.url(file).toString()).toHttpUrl()
        repeat(2) { hop ->
            transfer.checkActive()
            val response = sourceIo { request(address.toString(), from, until, transfer) }
            if (response.code in REDIRECTS) {
                response.use {
                    if (route != GitHubRoute.DIRECT) throw UnverifiedModelResponse()
                    address = redirect(address, source, file, it.locations.singleOrNull(), hop)
                }
                transfer.disconnect()
            } else {
                val length = until - from
                val contentRange = "bytes $from-${until - 1}/${file.bytes}"
                val expectedRange = response.code == 206 && response.ranges.singleOrNull() == contentRange
                val entireSmallFile = response.code == 200 && from == 0L && until == file.bytes &&
                    file.bytes <= RANGE_BYTES && response.ranges.isEmpty()
                val identity = response.encodings.isEmpty() || response.encodings.singleOrNull()?.equals("identity", ignoreCase = true) == true
                if ((expectedRange || entireSmallFile) && (response.length < 0 || response.length == length) && identity) {
                    // Only the approved single hop can issue a new asset. Reads never extend its life.
                    if (hop == 1) remember(address)
                    return response
                }
                response.close()
                transfer.disconnect()
                if (response.code !in 200..299) throw ModelSourceUnavailable()
                throw UnverifiedModelResponse()
            }
        }
        throw UnverifiedModelResponse()
    }

    private fun redirect(current: HttpUrl, source: LocalModelSource, file: LocalModelFile,
        location: String?, hop: Int): HttpUrl {
        val target = location?.let(current::resolve) ?: throw UnverifiedModelResponse()
        if (!source.allowsRedirect(current, target, file, hop)) throw UnverifiedModelResponse()
        return target
    }

    private inline fun <T> sourceIo(block: () -> T): T = try { block() }
    catch (_: InterruptedIOException) {
        if (Thread.currentThread().isInterrupted) throw CancellationException()
        throw ModelSourceTimeout()
    }
    catch (_: IOException) { throw ModelSourceUnavailable() }

    private companion object {
        const val RANGE_BYTES = 8L * 1024 * 1024
        const val INITIAL_BYTES = 1024L * 1024
        const val MIN_BYTES = 256L * 1024
        val FAST_NANOS = TimeUnit.SECONDS.toNanos(6)
        val SLOW_NANOS = TimeUnit.SECONDS.toNanos(24)
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
    }
}

private class PublicModelRequests {
    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(75, TimeUnit.SECONDS)
        .build()

    fun get(address: String, from: Long, until: Long, transfer: LocalModelTransfer): LocalModelRangeReply {
        val request = Request.Builder().url(address).get().header("Range", "bytes=$from-${until - 1}")
            .header("Accept-Encoding", "identity").build()
        val call = client.newCall(request)
        transfer.connect(call, client.connectionPool)
        val response = call.execute()
        val body = checkNotNull(response.body)
        return LocalModelRangeReply(response.code, body.contentLength(), body.byteStream(),
            response.headers.values("Location"), response.headers.values("Content-Range"), response.headers.values("Content-Encoding"))
    }
}

internal class ModelSourceUnavailable : IOException("Model source is unavailable")
internal class ModelSourceTimeout : IOException("Model source request timed out")
internal class UnverifiedModelResponse : IOException("Model source response did not match the catalog")

internal class LocalModelTransfer(private val nanoTime: () -> Long = System::nanoTime) {
    private val cancelled = AtomicBoolean()
    private val active = AtomicReference<Call>()
    private val deadline = nanoTime() + TimeUnit.MINUTES.toNanos(45)
    private var firstRequest = true

    fun hasTimedOut() = deadlineReached() && !cancelled.get()

    fun isCancelled() = cancelled.get()

    fun isStopped() = cancelled.get() || deadlineReached()

    fun checkActive() { if (isStopped() || Thread.currentThread().isInterrupted) throw CancellationException() }

    fun connect(call: Call, pool: ConnectionPool) {
        // Only the download worker starts calls. A confirmed retry can follow a route change.
        // Drop idle sockets from the previous transfer, then reuse this transfer's own connections.
        if (firstRequest) {
            firstRequest = false
            pool.evictAll()
        }
        val timeout = call.timeout()
        timeout.timeout(remainingCallTime(timeout.timeoutNanos()), TimeUnit.NANOSECONDS)
        active.set(call)
        if (isStopped()) call.cancel()
        checkActive()
    }

    fun remainingCallTime(callLimit: Long): Long {
        val remaining = deadline - nanoTime()
        if (remaining <= 0 || cancelled.get() || Thread.currentThread().isInterrupted) throw CancellationException()
        return if (callLimit == 0L) remaining else minOf(callLimit, remaining)
    }

    fun disconnect() { active.set(null) }

    fun cancel() { if (cancelled.compareAndSet(false, true)) active.getAndSet(null)?.cancel() }

    private fun deadlineReached() = nanoTime() - deadline >= 0
}
