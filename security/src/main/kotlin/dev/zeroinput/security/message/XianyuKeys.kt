package dev.zeroinput.security.message

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.text.Normalizer
import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.digests.SM3Digest
import org.bouncycastle.crypto.digests.WhirlpoolDigest
import org.bouncycastle.crypto.engines.SerpentEngine
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter

internal object XianyuKeys {
    private val secretDomain = "cipher_vault_crypto_secret_v1".toByteArray()
    private val saltSuffix = "\u0000cipher-vault-root-v1-sha256".toByteArray()

    /** Only the credential is NFC-normalized. The message always retains its original code points. */
    fun root(password: CharArray, fileDigest: ByteArray?, salt: ByteArray, profile: XianyuProfile): ByteArray {
        if (password.isEmpty() && fileDigest == null || fileDigest != null && fileDigest.size != 32 ||
            password.size > MessageLimits.CREDENTIAL_BYTES || salt.size != 16) throw MessageFailure()
        val sequence = CharBuffer.wrap(password)
        val normalized = if (Normalizer.isNormalized(sequence, Normalizer.Form.NFC)) password
            else Normalizer.normalize(sequence, Normalizer.Form.NFC).toCharArray()
        val bytes = try { utf8(normalized, MessageLimits.CREDENTIAL_BYTES) }
            finally { if (normalized !== password) normalized.fill('\u0000') }
        val composite = ByteArray(secretDomain.size + 2 + bytes.size + (fileDigest?.size ?: 0))
        try {
            val buffer = ByteBuffer.wrap(composite).put(secretDomain).put(0).put(bytes).put(0)
            if (fileDigest != null) buffer.put(fileDigest)
            val purposeSalt = hash(salt + saltSuffix)
            val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13).withSalt(purposeSalt)
                .withMemoryAsKB(profile.kdf.memoryKiB).withIterations(profile.kdf.iterations)
                .withParallelism(profile.lanes).build()
            return try {
                ByteArray(64).also { Argon2BytesGenerator().apply { init(params) }.generateBytes(composite, it) }
            } finally { params.clear(); purposeSalt.fill(0) }
        } finally { composite.fill(0); bytes.fill(0) }
    }

    private fun expand(root: ByteArray, purpose: String, size: Int): ByteArray {
        val info = "cipher-vault-crypto-expand-v1\u0000$purpose".toByteArray()
        val generator = HKDFBytesGenerator(SHA256Digest())
        generator.init(HKDFParameters(root, null, info))
        return ByteArray(size).also { generator.generateBytes(it, 0, it.size) }
    }

    fun metadata(encrypt: Boolean, root: ByteArray, nonce: ByteArray, boot: ByteArray, input: ByteArray): ByteArray {
        val key = expand(root, "opaque-metadata-v1", 32)
        return try { MessagePrimitives.aead(encrypt, MessageCipher.AES, key, nonce, boot, input) }
            finally { key.fill(0) }
    }

    fun mac(root: ByteArray, algorithm: String, aad: ByteArray, ciphertext: ByteArray): ByteArray {
        val digest = when (algorithm) {
            "sha256" -> SHA256Digest()
            "whirlpool" -> WhirlpoolDigest()
            "sm3" -> SM3Digest()
            else -> throw MessageFailure()
        }
        val key = expand(root, "mac-$algorithm", 32)
        return try {
            val mac = HMac(digest)
            mac.init(KeyParameter(key))
            mac.update(aad, 0, aad.size)
            mac.update(0.toByte())
            mac.update(ciphertext, 0, ciphertext.size)
            ByteArray(mac.macSize).also { mac.doFinal(it, 0) }
        } finally { key.fill(0); aad.fill(0) }
    }

    fun cascade(encrypt: Boolean, root: ByteArray, plan: XianyuPlan, input: ByteArray): ByteArray {
        val stages = plan.stages
        val material = expand(root, "stage-key-${plan.macAlgorithm}", stages.sumOf { it.cipher.keyBytes })
        var offset = if (encrypt) 0 else material.size
        var active = input
        try {
            for (index in if (encrypt) stages.indices else stages.indices.reversed()) {
                val (cipher, nonce) = stages[index]
                if (!encrypt) offset -= cipher.keyBytes
                val key = material.copyOfRange(offset, offset + cipher.keyBytes)
                val aad = "cvt-format-v1|stage$index|${cipher.id}".toByteArray()
                active = try {
                    if (cipher == XianyuCipher.SERPENT_GCM) serpent(encrypt, key, nonce, aad, active)
                    else MessagePrimitives.aead(encrypt, cipher.primitive ?: throw MessageFailure(), key, nonce, aad, active)
                } finally {
                    key.fill(0)
                    if (active !== input) active.fill(0)
                }
                if (encrypt) offset += cipher.keyBytes
            }
            return active
        } finally { material.fill(0) }
    }

    // Serpent is exclusive to this format. Keep it out of the portable ZeroInput cipher catalog.
    private fun serpent(encrypt: Boolean, key: ByteArray, nonce: ByteArray, aad: ByteArray, input: ByteArray): ByteArray {
        val engine = GCMBlockCipher.newInstance(SerpentEngine())
        engine.init(encrypt, AEADParameters(KeyParameter(key), 128, nonce, aad))
        val output = ByteArray(engine.getOutputSize(input.size))
        var complete = false
        try {
            val count = engine.processBytes(input, 0, input.size, output, 0)
            if (count + engine.doFinal(output, count) != output.size) throw MessageFailure()
            complete = true
            return output
        } catch (_: InvalidCipherTextException) {
            throw MessageFailure()
        } finally { if (!complete) output.fill(0) }
    }
}
