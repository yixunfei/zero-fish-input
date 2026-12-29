package dev.zeroinput.security.message

import java.util.Base64

/** Portable direct text. The authenticated binding separates it from messages with a public cover. */
object EnhancedText {
    private const val PREFIX = "ZIE1."
    private const val MAX_ENCODED = (MessageLimits.ENVELOPE_BYTES * 4 + 2) / 3
    private val envelope = MessageEnvelope()
    private val encoder = Base64.getUrlEncoder().withoutPadding()

    /** Reports untrusted credential and cost requirements. Only open authenticates the message. */
    fun inspect(text: String): MessageRequirements = withEnvelope(text) { _, requirements -> requirements }

    fun seal(secret: CharArray, credential: MessageCredential, stages: List<MessageStage>, kdf: MessageKdf): String {
        requirePortable(credential.mode)
        val payload = utf8(secret, MessageLimits.SECRET_BYTES)
        val sealed = try {
            binding().use { envelope.sealBoundPayload(it, payload, credential, stages, kdf) }
        } finally { payload.fill(0) }
        return try { PREFIX + encoder.encodeToString(sealed) } finally { sealed.fill(0) }
    }

    /** The caller supplies the approved cost for this operation and owns the returned characters. */
    fun open(text: String, credential: MessageCredential, kdf: MessageKdf): CharArray =
        withEnvelope(text) { bytes, requirements ->
            if (credential.mode != requirements.mode || kdf != requirements.kdf) throw MessageFailure()
            val payload = binding().use { context ->
                envelope.openBoundPayload(context, bytes, credential, expectedStage = null) { it == kdf }
            }
            try { utf8Chars(payload) } finally { payload.fill(0) }
        }

    private fun binding() = MessageBinding(4, hash(domain("direct-text-v1")))

    private fun requirePortable(mode: MessageCredentialMode) {
        if (mode == MessageCredentialMode.LOCAL_BIOMETRIC_PASSWORD) throw MessageFailure()
    }

    private inline fun <T> withEnvelope(text: String, consume: (ByteArray, MessageRequirements) -> T): T {
        if (!text.startsWith(PREFIX) || text.length - PREFIX.length !in 1..MAX_ENCODED) throw MessageFailure()
        val body = text.substring(PREFIX.length)
        val bytes = try { Base64.getUrlDecoder().decode(body) }
        catch (_: IllegalArgumentException) { throw MessageFailure() }
        return try {
            if (encoder.encodeToString(bytes) != body) throw MessageFailure()
            val requirements = envelope.inspect(bytes)
            requirePortable(requirements.mode)
            checkFrameSize(bytes)
            consume(bytes, requirements)
        } finally { bytes.fill(0) }
    }

    // Reject impossible layer counts and cut-off messages before any password derivation.
    // V1 has a 44-byte header, 24 fixed metadata bytes, and one 16-byte tag per layer.
    private fun checkFrameSize(bytes: ByteArray) {
        val metadata = (bytes[18].toInt() and 255) * 256 + (bytes[19].toInt() and 255)
        for (count in 1..MessageCipher.entries.size) {
            val frame = bytes.size - 44 - metadata - 16 * count
            if (frame !in 64..MessageLimits.FRAME_BYTES || frame % 64 != 0) continue
            // Each descriptor contains two bytes and a nonce. Only XChaCha20 has a 24-byte nonce.
            val extra = metadata - 24 - 14 * count
            if (extra == 12 || extra == 0 && count < MessageCipher.entries.size) return
        }
        throw MessageFailure()
    }
}
