package dev.zeroinput.ime.textstego

import android.os.Handler
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ui.CipherFormat
import dev.zeroinput.security.message.*
import java.lang.ref.WeakReference

internal fun CipherFormat.supports(mode: MessageCredentialMode) = when (this) {
    CipherFormat.ENHANCED -> mode != MessageCredentialMode.LOCAL_BIOMETRIC_PASSWORD
    CipherFormat.JWE -> mode == MessageCredentialMode.PASSPHRASE || mode == MessageCredentialMode.RANDOM_KEY
    CipherFormat.XIANYU -> mode.password && mode != MessageCredentialMode.LOCAL_BIOMETRIC_PASSWORD ||
        mode == MessageCredentialMode.KEY_FILE
}

/** A bounded, unauthenticated preflight. Only an authenticated open can produce a result. */
internal fun CipherFormat.requirements(text: String, mode: MessageCredentialMode): MessageRequirements = when (this) {
    CipherFormat.ENHANCED -> EnhancedText.inspect(text)
    CipherFormat.JWE -> MessageRequirements(JweText.inspect(text), MessageKdf.NONE)
    // The public CVT header does not disclose whether a key file is required.
    CipherFormat.XIANYU -> MessageRequirements(mode, XianyuText.inspect(text))
}

/** Worker-owned factors and exact text. Never captured by the editor or the delivery callback. */
internal class CipherRequest(
    private val format: CipherFormat,
    private val mode: MessageCredentialMode,
    val kdf: MessageKdf,
    private val stages: List<MessageStage>,
    private val suite: XianyuSuite,
    private val decrypt: Boolean,
    private val body: CharArray,
    private val secret: CharArray,
    private val file: ByteArray?,
) : AutoCloseable {
    fun process(delivery: StegoDelivery) {
        if (!format.supports(mode) || mode.file != (file != null) ||
            file != null && file.size != 32 || (mode == MessageCredentialMode.KEY_FILE) != secret.isEmpty())
            throw MessageFailure()
        if (format == CipherFormat.XIANYU) {
            if (decrypt) delivery.result = XianyuText.open(String(body), secret, kdf, file)
            else delivery.encoded = XianyuText.seal(body, secret, suite, kdf, file)
            return
        }
        MessageCredential(mode, secret, file).use { key ->
            if (format == CipherFormat.JWE) {
                if (kdf != MessageKdf.NONE) throw MessageFailure()
                if (decrypt) delivery.result = JweText.open(String(body), key)
                else delivery.encoded = JweText.seal(body, key)
            } else {
                if (decrypt) delivery.result = EnhancedText.open(String(body), key, kdf)
                else delivery.encoded = EnhancedText.seal(body, key, stages, kdf)
            }
        }
    }

    override fun close() {
        body.fill('\u0000')
        secret.fill('\u0000')
        file?.fill(0)
    }
}

internal class CipherCryptoTask(
    private val operation: StegoCryptoOperation,
    private val owner: WeakReference<CipherWorkspace>,
    private val main: Handler,
    private val request: CipherRequest?,
    private val generateBits: Int,
) : Runnable, AutoCloseable {
    override fun run() {
        val delivery = StegoDelivery()
        try {
            delivery.compute {
                if (!operation.current()) return@compute
                when {
                    request == null -> delivery.result = MessageRandomKey.generate(generateBits)
                    request.kdf != MessageKdf.NONE && !operation.reserveHeadroom(request.kdf) ->
                        delivery.failure = R.string.stego_memory_unavailable
                    operation.current() -> request.process(delivery)
                }
            }
        } finally {
            close()
            operation.offer(delivery)
            if (!operation.current() || !main.post {
                owner.get()?.publish(operation, request == null) ?: operation.close()
            }) operation.close()
        }
    }
    override fun close() { request?.close() }
}
