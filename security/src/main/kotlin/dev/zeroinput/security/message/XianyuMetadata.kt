package dev.zeroinput.security.message

import java.security.MessageDigest
import java.util.Base64
import org.bouncycastle.util.encoders.Hex
import org.json.JSONException
import org.json.JSONObject

internal class XianyuStage(val cipher: XianyuCipher, val nonce: ByteArray) {
    operator fun component1() = cipher
    operator fun component2() = nonce

    fun description() = linkedMapOf(
        "id" to cipher.id,
        "nonce" to Base64.getEncoder().encodeToString(nonce),
        "keyBits" to cipher.keyBytes * 8,
    )
}

/** Only unsigned text messages are handled here. No filename or external AAD comes from the caller. */
internal class XianyuPlan(
    private val algorithm: String,
    private val profile: XianyuProfile,
    val stages: List<XianyuStage>,
    val macAlgorithm: String = "sha256",
) {
    private fun parameters() = linkedMapOf<String, Any?>(
        "algorithm" to algorithm,
        "strength" to profile.id,
        "keyBits" to 256,
        "macAlgorithm" to macAlgorithm,
        "signatureMode" to "none",
    )

    private fun destination() = mapOf("fileName" to "text_message.txt", "mediaType" to "text/plain;charset=utf-8")

    fun associatedData(salt: ByteArray): ByteArray = encode(linkedMapOf<String, Any?>("version" to 1).apply {
        putAll(parameters())
        put("salt", Base64.getEncoder().encodeToString(salt))
        put("stages", stages.map(XianyuStage::description))
        putAll(destination())
        put("kdf", linkedMapOf("id" to "argon2id", "memoryKib" to profile.kdf.memoryKiB,
            "iterations" to profile.kdf.iterations, "parallelism" to profile.lanes))
        put("paddingMode", PADDING)
    }).toByteArray()

    fun metadata(paddedLength: Int, mac: ByteArray): ByteArray = encode(parameters().apply {
        put("padding", linkedMapOf("mode" to PADDING, "cipherPlainBytes" to paddedLength))
        put("stages", stages.map(XianyuStage::description))
        put("encoding", "bytes")
        putAll(destination())
        put("mac", Hex.toHexString(mac))
        put("signature", null)
    }).toByteArray()

    companion object {
        private const val PADDING = "adaptive-random-v1"

        // CVT authenticates Dart's insertion order and unescaped solidus. JSONObject key order
        // differs between the JVM and Android. Only our bounded, fixed-schema values enter here.
        private fun encode(value: Any?): String = when (value) {
            null -> "null"
            is Int -> value.toString()
            is String -> JSONObject.quote(value).replace("\\/", "/")
            is List<*> -> value.joinToString(",", "[", "]", transform = ::encode)
            is Map<*, *> -> value.entries.joinToString(",", "{", "}") { encode(it.key) + ":" + encode(it.value) }
            else -> throw MessageFailure()
        }

        /** Validate the tag before parsing, and demand the exact text schema before opening a layer. */
        fun authenticate(raw: ByteArray, profile: XianyuProfile, root: ByteArray,
                         salt: ByteArray, ciphertext: ByteArray): XianyuPlan {
            // At most three containers plus one object per cipher. Bound parser recursion even
            // for authenticated input controlled by the sender. No valid string contains { or [.
            if (raw.count { it == 123.toByte() || it == 91.toByte() } > 10) throw MessageFailure()
            try {
                val metadata = JSONObject(String(raw, Charsets.UTF_8))
                val algorithm = metadata.getString("algorithm")
                val entries = metadata.getJSONArray("stages")
                if (entries.length() !in 1..7) throw MessageFailure()
                val stages = List(entries.length()) { parseStage(entries.getJSONObject(it)) }
                val ciphers = stages.map(XianyuStage::cipher)
                if (ciphers.distinct().size != ciphers.size) throw MessageFailure()
                if (algorithm != "custom_cascade" && XianyuSuite.entries.none { it.id == algorithm && it.ciphers == ciphers })
                    throw MessageFailure()
                val plan = XianyuPlan(algorithm, profile, stages, metadata.getString("macAlgorithm"))
                val paddedLength = ciphertext.size - 16 * stages.size
                if (paddedLength !in 30..(MessageLimits.SECRET_BYTES + 268)) throw MessageFailure()
                val expected = XianyuKeys.mac(root, plan.macAlgorithm, plan.associatedData(salt), ciphertext)
                try {
                    val canonical = plan.metadata(paddedLength, expected)
                    try {
                        // Exact comparison also rejects duplicate keys, unsupported signatures,
                        // altered KDF/width claims and noncanonical Base64 or MAC fields.
                        if (!MessageDigest.isEqual(raw, canonical)) throw MessageFailure()
                    } finally { canonical.fill(0) }
                } finally { expected.fill(0) }
                return plan
            } catch (_: JSONException) {
                throw MessageFailure()
            }
        }

        private fun parseStage(value: JSONObject): XianyuStage {
            val id = value.getString("id")
            val cipher = XianyuCipher.entries.singleOrNull { it.id == id } ?: throw MessageFailure()
            val nonce = try { Base64.getDecoder().decode(value.getString("nonce")) }
                catch (_: IllegalArgumentException) { throw MessageFailure() }
            if (nonce.size != cipher.nonceBytes) throw MessageFailure()
            return XianyuStage(cipher, nonce)
        }
    }
}
