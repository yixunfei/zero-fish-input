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

internal data class LocalModelSource(
    val repository: String,
    val revision: String,
    val license: LocalModelLicense,
    val projectRelease: Boolean = false,
) {
    init {
        if (projectRelease) {
            require(repository == PROJECT && revision.matches(Regex("resources-local-gguf-[0-9]{8}-v[1-9][0-9]*")))
        } else {
            require(repository.matches(Regex("[A-Za-z0-9-]+/[A-Za-z0-9._-]+")) && revision.matches(Regex("[a-f0-9]{40}")))
        }
    }

    fun url(file: LocalModelFile) = if (projectRelease) {
        "https://github.com/$repository/releases/download/$revision/${file.name}".toHttpUrl()
    } else {
        "https://huggingface.co/$repository/resolve/$revision/${file.name}".toHttpUrl()
    }

    fun allowsRedirect(current: HttpUrl, target: HttpUrl, file: LocalModelFile, hop: Int): Boolean {
        if (!target.isHttps || target.port != 443 || target.username.isNotEmpty() ||
            target.password.isNotEmpty() || target.fragment != null) return false
        if (projectRelease) {
            return current.host == "github.com" && hop == 0 && target.host == "release-assets.githubusercontent.com" &&
                RELEASE_ASSET.matches(target.encodedPath)
        }
        return current.host == "huggingface.co" && when (target.host) {
            "huggingface.co" -> hop == 0 && target.encodedPath == "/api/resolve-cache/models/$repository/$revision/${file.name}"
            "us.aws.cdn.hf.co" -> target.encodedPath.startsWith("/xet-bridge-us/")
            else -> false
        }
    }

    private companion object {
        const val PROJECT = "yixunfei/zero-fish-input"
        val RELEASE_ASSET = Regex("/github-production-release-asset/1358954728/[a-f0-9-]{36}")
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
                val size = sourceIo { checkNotNull(input).read(bytes, start, minOf(count.toLong(), until - offset).toInt()) }
                if (size <= 0) throw ModelSourceUnavailable()
                offset += size
                return size
            }

            private fun finishChunk() {
                val stream = input ?: return
                try {
                    if (sourceIo { stream.read() } != -1) throw UnverifiedModelResponse()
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
        var address = source.url(file)
        repeat(4) { hop ->
            transfer.checkActive()
            val request = Request.Builder().url(address).get()
                .header("Range", "bytes=$from-${until - 1}")
                .header("Accept-Encoding", "identity").build()
            val call = client.newCall(request)
            transfer.connect(call)
            val response = sourceIo { call.execute() }
            if (response.code in REDIRECTS) {
                response.use {
                    address = redirect(address, source, file, it.header("Location"), hop)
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
                if (!response.isSuccessful) throw ModelSourceUnavailable()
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
    catch (_: IOException) { throw ModelSourceUnavailable() }

    private companion object {
        const val RANGE_BYTES = 8L * 1024 * 1024
        val REDIRECTS = setOf(301, 302, 303, 307, 308)
    }
}

internal class ModelSourceUnavailable : IOException("Model source is unavailable")
internal class UnverifiedModelResponse : IOException("Model source response did not match the catalog")

internal class LocalModelTransfer {
    private val cancelled = AtomicBoolean()
    private val active = AtomicReference<Call>()
    private val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(45)

    fun hasTimedOut() = deadlineReached() && !cancelled.get()

    fun isStopped() = cancelled.get() || deadlineReached()

    fun checkActive() { if (isStopped() || Thread.currentThread().isInterrupted) throw CancellationException() }

    fun connect(call: Call) {
        active.set(call)
        if (isStopped()) call.cancel()
        checkActive()
    }

    fun disconnect() { active.set(null) }

    fun cancel() { if (cancelled.compareAndSet(false, true)) active.getAndSet(null)?.cancel() }

    private fun deadlineReached() = System.nanoTime() - deadline >= 0
}
