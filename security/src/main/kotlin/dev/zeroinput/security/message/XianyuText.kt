package dev.zeroinput.security.message

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Xianyu Lock's CVTENC01 symmetric text format. Call seal/open on the bounded crypto worker.
 * fileDigest is SHA-256 of a single 32-byte to 1-MiB file, never a ZeroInput file factor.
 * The caller owns the password, fileDigest and any returned plaintext.
 */
object XianyuText {
    private const val MAX_TEXT = 8192
    private const val BOOT_BYTES = 38
    private const val HEADER_BYTES = BOOT_BYTES + 1 + 12 + 4
    private val magic = "CVTENC01".toByteArray()

    /** Unauthenticated cost hint only. Calling open requires explicit approval of the same profile. */
    fun inspect(text: String): MessageKdf = parse(text).profile.kdf

    fun seal(secret: CharArray, password: CharArray, suite: XianyuSuite, kdf: MessageKdf,
             fileDigest: ByteArray? = null): String {
        val profile = XianyuProfile.from(kdf)
        if (secret.isEmpty()) throw MessageFailure()
        val plain = utf8(secret, MessageLimits.SECRET_BYTES)
        try {
            val random = SecureRandom()
            val salt = ByteArray(16).also(random::nextBytes)
            val root = XianyuKeys.root(password, fileDigest, salt, profile)
            try {
                val text = encrypt(plain, root, profile, suite, random, salt)
                // Re-read the exact encoded message, without a second Argon2 allocation.
                val check = decrypt(parse(text), root)
                try {
                    if (!MessageDigest.isEqual(plain, check)) throw MessageFailure()
                } finally { check.fill(0) }
                return text
            } finally { root.fill(0) }
        } finally { plain.fill(0) }
    }

    fun open(text: String, password: CharArray, kdf: MessageKdf, fileDigest: ByteArray? = null): CharArray {
        val envelope = parse(text)
        if (envelope.profile.kdf != kdf) throw MessageFailure()
        val root = XianyuKeys.root(password, fileDigest, envelope.salt, envelope.profile)
        val plain = try { decrypt(envelope, root) } finally { root.fill(0) }
        return try { utf8Chars(plain) } finally { plain.fill(0) }
    }

    private fun encrypt(plain: ByteArray, root: ByteArray, profile: XianyuProfile,
                        suite: XianyuSuite, random: SecureRandom, salt: ByteArray): String {
        val boot = ByteBuffer.allocate(BOOT_BYTES).put(magic).put(1)
            .putInt(profile.kdf.memoryKiB).putInt(profile.kdf.iterations).putInt(profile.lanes)
            .put(16).put(salt).array()
        val plan = XianyuPlan(suite.id, profile, suite.ciphers.map {
            XianyuStage(it, ByteArray(it.nonceBytes).also(random::nextBytes))
        })
        val padded = pad(plain, random)
        val body = try { XianyuKeys.cascade(true, root, plan, padded) } finally { padded.fill(0) }
        val mac = XianyuKeys.mac(root, plan.macAlgorithm, plan.associatedData(salt), body)
        val metadata = try { plan.metadata(padded.size, mac) } finally { mac.fill(0) }
        val nonce = ByteArray(12).also(random::nextBytes)
        val protected = try { XianyuKeys.metadata(true, root, nonce, boot, metadata) }
            finally { metadata.fill(0) }
        val envelope = ByteBuffer.allocate(HEADER_BYTES + protected.size + body.size)
            .put(boot).put(12).put(nonce).putInt(protected.size).put(protected).put(body).array()
        return Base64.getEncoder().encodeToString(envelope)
    }

    private fun decrypt(envelope: Envelope, root: ByteArray): ByteArray {
        val raw = XianyuKeys.metadata(false, root, envelope.nonce, envelope.boot, envelope.metadata)
        val plan = try { XianyuPlan.authenticate(raw, envelope.profile, root, envelope.salt, envelope.body) }
            finally { raw.fill(0) }
        val padded = XianyuKeys.cascade(false, root, plan, envelope.body)
        return try { unpad(padded) } finally { padded.fill(0) }
    }

    private class Envelope(
        val boot: ByteArray, val profile: XianyuProfile, val salt: ByteArray,
        val nonce: ByteArray, val metadata: ByteArray, val body: ByteArray,
    )

    private fun parse(text: String): Envelope {
        if (text.length !in 1..MAX_TEXT || text.length % 4 != 0) throw MessageFailure()
        val bytes = try { Base64.getDecoder().decode(text) }
            catch (_: IllegalArgumentException) { throw MessageFailure() }
        if (bytes.size < HEADER_BYTES || Base64.getEncoder().encodeToString(bytes) != text) throw MessageFailure()
        val buffer = ByteBuffer.wrap(bytes)
        if (!ByteArray(8).also(buffer::get).contentEquals(magic) || buffer.get().toInt() != 1) throw MessageFailure()
        val memory = buffer.int
        val iterations = buffer.int
        val lanes = buffer.int
        val profile = XianyuProfile.entries.singleOrNull {
            it.kdf.memoryKiB == memory && it.kdf.iterations == iterations && it.lanes == lanes
        } ?: throw MessageFailure()
        if (buffer.get().toInt() != 16) throw MessageFailure()
        val salt = ByteArray(16).also(buffer::get)
        if (buffer.get().toInt() != 12) throw MessageFailure()
        val nonce = ByteArray(12).also(buffer::get)
        val length = buffer.int
        if (length !in 256..2048 || buffer.remaining() - length !in 46..(MessageLimits.SECRET_BYTES + 268 + 7 * 16))
            throw MessageFailure()
        val metadata = ByteArray(length).also(buffer::get)
        val body = ByteArray(buffer.remaining()).also(buffer::get)
        return Envelope(bytes.copyOf(BOOT_BYTES), profile, salt, nonce, metadata, body)
    }

    // CVT's max(255, ceil(plaintextBytes / 20)) is always 255 within the IME text budget.
    private fun pad(plain: ByteArray, random: SecureRandom): ByteArray {
        val padding = 16 + random.nextInt(240)
        val bytes = ByteArray(13 + plain.size + padding).also(random::nextBytes)
        return ByteBuffer.wrap(bytes).put(1).putInt(padding).putLong(plain.size.toLong()).put(plain).array()
    }

    private fun unpad(bytes: ByteArray): ByteArray {
        val buffer = ByteBuffer.wrap(bytes)
        if (buffer.remaining() < 13 || buffer.get().toInt() != 1) throw MessageFailure()
        val padding = buffer.int
        val size = buffer.long
        if (padding !in 16..255 || size !in 1L..MessageLimits.SECRET_BYTES.toLong() ||
            size + padding != buffer.remaining().toLong()) throw MessageFailure()
        return ByteArray(size.toInt()).also(buffer::get)
    }
}
