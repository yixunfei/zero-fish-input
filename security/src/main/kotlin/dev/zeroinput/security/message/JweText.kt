package dev.zeroinput.security.message

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.engines.AESWrapEngine
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.KeyParameter

/** RFC 7516 compact JWE with a deliberately small RFC 7518 algorithm allowlist. */
object JweText {
    private const val KEY_BYTES = 32
    private const val TAG_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_WRAP_OVERHEAD = 8
    private const val MAX_UNITS = 8192

    /** Unauthenticated credential hint only. The worker revalidates the exact submitted token. */
    fun inspect(text: String): MessageCredentialMode = parse(text).header.mode

    fun seal(secret: CharArray, credential: MessageCredential): String {
        if (secret.isEmpty()) throw MessageFailure()
        val random = SecureRandom()
        val header = JweHeader.forEncryption(credential.mode, random)
        val plain = utf8(secret, MessageLimits.SECRET_BYTES)
        try {
            return withKey(header, credential) { key ->
                val compact = encrypt(header, key, plain, random)
                val parsed = parse(compact)
                if (!header.sameParameters(parsed.header)) throw MessageFailure()
                // Exercise the complete wire format and unwrap path without repeating PBKDF2.
                val recovered = decrypt(parsed, key)
                try {
                    if (!MessageDigest.isEqual(plain, recovered)) throw MessageFailure()
                } finally { recovered.fill(0) }
                compact
            }
        } finally { plain.fill(0) }
    }

    fun open(text: String, credential: MessageCredential): CharArray {
        val parsed = parse(text)
        val plain = withKey(parsed.header, credential) { key -> decrypt(parsed, key) }
        return try { utf8Chars(plain) } finally { plain.fill(0) }
    }

    private fun encrypt(header: JweHeader, key: ByteArray, plain: ByteArray, random: SecureRandom): String {
        val aad = encode(header.bytes())
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val contentKey = if (header.direct) key else ByteArray(KEY_BYTES).also(random::nextBytes)
        try {
            val wrapped = if (header.direct) "" else encode(wrap(true, key, contentKey))
            val body = MessagePrimitives.aead(true, MessageCipher.AES, contentKey, iv, aad.toByteArray(Charsets.US_ASCII), plain)
            val ciphertext = encode(body.copyOfRange(0, plain.size))
            val tag = encode(body.copyOfRange(plain.size, body.size))
            return listOf(aad, wrapped, encode(iv), ciphertext, tag).joinToString(".")
        } finally { if (!header.direct) contentKey.fill(0) }
    }

    private fun decrypt(parts: Parts, key: ByteArray): ByteArray {
        val contentKey = if (parts.header.direct) key else wrap(false, key, parts.wrapped)
        return try {
            if (contentKey.size != KEY_BYTES) throw MessageFailure()
            MessagePrimitives.aead(false, MessageCipher.AES, contentKey, parts.iv, parts.aad, parts.body)
        } finally { if (!parts.header.direct) contentKey.fill(0) }
    }

    private fun wrap(encrypt: Boolean, key: ByteArray, input: ByteArray): ByteArray {
        val parameter = KeyParameter(key)
        try {
            val engine = AESWrapEngine()
            engine.init(encrypt, parameter)
            return if (encrypt) engine.wrap(input, 0, input.size) else engine.unwrap(input, 0, input.size)
        } catch (_: InvalidCipherTextException) {
            throw MessageFailure()
        } finally { parameter.key.fill(0) }
    }

    private fun <T> withKey(header: JweHeader, credential: MessageCredential, action: (ByteArray) -> T): T {
        if (credential.mode != header.mode) throw MessageFailure()
        val key = credential.withFactors { text, _ ->
            if (text.isEmpty()) throw MessageFailure()
            val bytes = utf8(text, MessageLimits.CREDENTIAL_BYTES)
            try {
                if (header.direct) decodeRawKey(bytes)
                else PKCS5S2ParametersGenerator(SHA512Digest()).run {
                    init(bytes, header.pbkdfSalt(), header.iterations)
                    (generateDerivedParameters(KEY_BYTES * 8) as KeyParameter).key
                }
            } finally { bytes.fill(0) }
        }
        return try { action(key) } finally { key.fill(0) }
    }

    private fun decodeRawKey(text: ByteArray): ByteArray {
        if (text.size != 43) throw MessageFailure()
        val bytes = try { Base64.getUrlDecoder().decode(text) }
        catch (_: IllegalArgumentException) { throw MessageFailure() }
        val canonical = Base64.getUrlEncoder().withoutPadding().encode(bytes)
        try {
            if (bytes.size == KEY_BYTES && MessageDigest.isEqual(text, canonical)) return bytes
            bytes.fill(0)
            throw MessageFailure()
        } finally { canonical.fill(0) }
    }

    private class Parts(
        val header: JweHeader,
        val aad: ByteArray,
        val wrapped: ByteArray,
        val iv: ByteArray,
        val body: ByteArray,
    )

    private fun parse(text: String): Parts {
        if (text.length !in 1..MAX_UNITS) throw MessageFailure()
        val fields = text.split('.', limit = 6)
        if (fields.size != 5) throw MessageFailure()
        val header = JweHeader.parse(decode(fields[0], 1, 512))
        val wrappedSize = if (header.direct) 0 else KEY_BYTES + KEY_WRAP_OVERHEAD
        return Parts(header, fields[0].toByteArray(Charsets.US_ASCII),
            decode(fields[1], wrappedSize), decode(fields[2], IV_BYTES),
            decode(fields[3], 1, MessageLimits.SECRET_BYTES) + decode(fields[4], TAG_BYTES))
    }

    internal fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    internal fun decode(value: String, minimum: Int, maximum: Int = minimum): ByteArray {
        if (value.length !in (minimum * 4 + 2) / 3..(maximum * 4 + 2) / 3) throw MessageFailure()
        val bytes = try { Base64.getUrlDecoder().decode(value) }
        catch (_: IllegalArgumentException) { throw MessageFailure() }
        if (bytes.size !in minimum..maximum || encode(bytes) != value) throw MessageFailure()
        return bytes
    }
}
