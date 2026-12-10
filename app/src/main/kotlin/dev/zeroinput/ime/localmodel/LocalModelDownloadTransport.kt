package dev.zeroinput.ime.localmodel

import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.net.Proxy
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal enum class LocalModelLicense { APACHE_2, FUN_ASR_1_1, MIT }

internal data class LocalModelSource(val repository: String, val revision: String, val license: LocalModelLicense) {
    init {
        require(repository.matches(Regex("[A-Za-z0-9-]+/[A-Za-z0-9._-]+")) && revision.matches(Regex("[a-f0-9]{40}")))
    }
}

/** Explicit requests for the approved public model files. */
internal class LocalModelDownloadTransport {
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

    fun open(source: LocalModelSource, file: LocalModelFile, transfer: LocalModelTransfer): InputStream =
        object : InputStream() {
            private var offset = 0L
            private var until = 0L
            private var response: Response? = null
            private var input: InputStream? = null
            private var closed = false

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
                    if (offset == file.bytes) return -1
                    until = minOf(offset + RANGE_BYTES, file.bytes)
                    response = requestRange(source, file, offset, until, transfer)
                    input = checkNotNull(response?.body).byteStream()
                }
                val size = checkNotNull(input).read(bytes, start, minOf(count.toLong(), until - offset).toInt())
                if (size <= 0) throw IOException("Incomplete model range")
                offset += size
                return size
            }

            private fun finishChunk() {
                val stream = input ?: return
                try {
                    if (stream.read() != -1) throw IOException("Model source exceeded the requested range")
                } finally { closeResponse() }
            }

            private fun closeResponse() {
                response?.close()
                transfer.disconnect()
                input = null
                response = null
            }

            override fun close() { closed = true; closeResponse() }
        }

    private fun requestRange(source: LocalModelSource, file: LocalModelFile, from: Long, until: Long,
        transfer: LocalModelTransfer): Response {
        val start = "https://huggingface.co/${source.repository}/resolve/${source.revision}/${file.name}".toHttpUrl()
        var address = start
        repeat(4) { hop ->
            transfer.checkActive()
            val request = Request.Builder().url(address).get()
                .header("Range", "bytes=$from-${until - 1}")
                .header("Accept-Encoding", "identity").build()
            val call = client.newCall(request)
            transfer.connect(call)
            val response = call.execute()
            if (response.code in REDIRECTS) {
                response.use {
                    address = redirect(start, address, source, file.name, it.header("Location"), hop)
                    transfer.disconnect()
                }
            } else {
                val body = response.body
                val length = until - from
                val contentRange = "bytes $from-${until - 1}/${file.bytes}"
                val expectedRange = response.code == 206 && response.header("Content-Range") == contentRange
                val entireSmallFile = response.code == 200 && from == 0L && until == file.bytes && file.bytes <= RANGE_BYTES
                val encoding = response.header("Content-Encoding")
                if (body != null && (expectedRange || entireSmallFile) &&
                    (body.contentLength() < 0 || body.contentLength() == length) && (encoding == null || encoding == "identity")) return response
                response.close()
                transfer.disconnect()
                throw IOException("Unexpected model download response")
            }
        }
        throw IOException("Too many model download redirects")
    }

    private fun redirect(start: HttpUrl, current: HttpUrl, source: LocalModelSource, name: String,
        location: String?, hop: Int): HttpUrl {
        val target = location?.let(current::resolve) ?: throw IOException("Missing model download location")
        val cachePath = "/api/resolve-cache/models/${source.repository}/${source.revision}/$name"
        val allowed = current.host == start.host && when (target.host) {
            start.host -> hop == 0 && target.encodedPath == cachePath
            "us.aws.cdn.hf.co" -> target.encodedPath.startsWith("/xet-bridge-us/")
            else -> false
        }
        if (!allowed || !target.isHttps || target.port != 443 || target.username.isNotEmpty() ||
            target.password.isNotEmpty() || target.fragment != null) throw IOException("Unreviewed model download location")
        return target
    }

    private companion object {
        const val RANGE_BYTES = 8L * 1024 * 1024
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
    }
}

internal class LocalModelTransfer {
    private val cancelled = AtomicBoolean()
    private val active = AtomicReference<Call>()
    private val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(45)

    fun isCancelled() = cancelled.get() || System.nanoTime() - deadline >= 0

    fun checkActive() {
        if (isCancelled() || Thread.currentThread().isInterrupted) throw CancellationException()
    }

    fun connect(call: Call) {
        active.set(call)
        if (isCancelled()) call.cancel()
        checkActive()
    }

    fun disconnect() { active.set(null) }

    fun cancel() { if (cancelled.compareAndSet(false, true)) active.getAndSet(null)?.cancel() }
}
