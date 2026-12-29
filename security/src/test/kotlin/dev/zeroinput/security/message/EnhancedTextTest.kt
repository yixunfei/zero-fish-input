package dev.zeroinput.security.message

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EnhancedTextTest {
    private val aes = listOf(MessageStage(MessageCipher.AES))
    private val sample = "  中文\r\n e\u0301 🌍\t ".toCharArray()
    private val none = MessageKdf.NONE
    private val standard = MessageKdf.STANDARD

    private fun randomKey(bits: Int = 256): MessageCredential {
        val chars = MessageRandomKey.generate(bits)
        return try { MessageCredential(MessageCredentialMode.RANDOM_KEY, chars) } finally { chars.fill('\u0000') }
    }

    private fun verifyRoundTrip(plain: CharArray, key: MessageCredential, stages: List<MessageStage>, kdf: MessageKdf) {
        val text = EnhancedText.seal(plain, key, stages, kdf)
        assertTrue(text.startsWith("ZIE1."))
        assertFalse('=' in text)
        assertEquals(MessageRequirements(key.mode, kdf), EnhancedText.inspect(text))
        val restored = EnhancedText.open(text, key, kdf)
        try { assertTrue(plain.contentEquals(restored)) } finally { restored.fill('\u0000') }
    }

    @Test fun longRandomMasterKeysAndOrderedLayersPreserveExactUnicodeAndWhitespace() {
        for (bits in listOf(256, 512, 1024, 2048)) randomKey(bits).use { key ->
            val stages = MessageCipher.entries.reversed().map(::MessageStage)
            verifyRoundTrip(sample, key, stages, none)
            verifyRoundTrip(CharArray(MessageLimits.SECRET_BYTES) { ' ' }, key, stages, none)
            assertFalse(EnhancedText.seal(sample, key, stages, none) == EnhancedText.seal(sample, key, stages, none))
        }
    }

    @Test fun portableCredentialsRequireBothTheRightFactorsAndTheApprovedCost() {
        val password = charArrayOf('x')
        val file = ByteArray(32) { it.toByte() }
        val random = MessageRandomKey.generate(512)
        try {
            for (mode in listOf(MessageCredentialMode.PASSPHRASE, MessageCredentialMode.PASSPHRASE_FILE,
                MessageCredentialMode.KEY_FILE, MessageCredentialMode.RANDOM_KEY_FILE)) {
                val chars = if (mode.password) password else if (mode == MessageCredentialMode.KEY_FILE) charArrayOf() else random
                val kdf = if (mode.password) standard else none
                MessageCredential(mode, chars, file.takeIf { mode.file }).use { key ->
                    verifyRoundTrip(sample, key, aes, kdf)
                }
            }
            MessageCredential(MessageCredentialMode.PASSPHRASE, password).use { key ->
                val text = EnhancedText.seal(sample, key, aes, standard)
                assertThrows(MessageFailure::class.java) { EnhancedText.open(text, key, MessageKdf.HIGH_MEMORY) }
            }
            MessageCredential(MessageCredentialMode.KEY_FILE, charArrayOf(), file).use { key ->
                val text = EnhancedText.seal(sample, key, aes, none)
                MessageCredential(key.mode, charArrayOf(), ByteArray(32)).use { wrong ->
                    assertThrows(MessageFailure::class.java) { EnhancedText.open(text, wrong, none) }
                }
            }
        } finally { password.fill('\u0000'); random.fill('\u0000'); file.fill(0) }
    }

    @Test fun invalidOrOversizedPlaintextAndDuplicateStagesCannotProduceCiphertext() {
        randomKey().use { key ->
            for (plain in listOf(charArrayOf(), charArrayOf('\u0000'), charArrayOf('\ud800'), CharArray(683) { '界' })) {
                assertThrows(MessageFailure::class.java) { EnhancedText.seal(plain, key, aes, none) }
            }
            assertThrows(MessageFailure::class.java) { EnhancedText.seal(sample, key, aes + aes, none) }
            assertThrows(MessageFailure::class.java) { EnhancedText.seal(sample, key, aes, standard) }
        }
    }

    @Test fun unsupportedVersionsPaddingNoncanonicalSpellingAndTruncationFailPreflight() {
        randomKey().use { key ->
            val text = EnhancedText.seal(CharArray(30) { 'x' }, key, aes, none)
            // 226 bytes have four unused low bits in the last Base64url character.
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
            val noncanonical = text.dropLast(1) + alphabet[alphabet.indexOf(text.last()) or 1]
            for (invalid in listOf("", "ZIE1.", "ZIE1." + "A".repeat(3164), text.dropLast(4), " $text",
                text + "==", text + "\n", text.replaceFirst("ZIE1.", "ZIE2."), noncanonical)) {
                assertThrows(MessageFailure::class.java) { EnhancedText.inspect(invalid) }
                assertThrows(MessageFailure::class.java) { EnhancedText.open(invalid, key, none) }
            }
        }
    }

    @Test fun modifiedTagWrongKeyAndDeviceOnlyMessagesDoNotReturnPlaintext() {
        randomKey().use { key ->
            val text = EnhancedText.seal(sample, key, aes, none)
            randomKey().use { wrong -> assertThrows(MessageFailure::class.java) { EnhancedText.open(text, wrong, none) } }
            val bytes = decode(text)
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
            assertThrows(MessageFailure::class.java) { EnhancedText.open(encode(bytes), key, none) }
            bytes[16] = MessageCredentialMode.LOCAL_BIOMETRIC_PASSWORD.id.toByte()
            bytes[17] = standard.id.toByte()
            assertThrows(MessageFailure::class.java) { EnhancedText.inspect(encode(bytes)) }
            MessageCredential(MessageCredentialMode.LOCAL_BIOMETRIC_PASSWORD, charArrayOf('x')).use { local ->
                assertThrows(MessageFailure::class.java) { EnhancedText.seal(sample, local, aes, standard) }
                assertThrows(MessageFailure::class.java) { EnhancedText.open(encode(bytes), local, standard) }
            }
        }
    }

    @Test fun rewrappingAnEnvelopeCannotCrossTheSteganographyBoundary() {
        randomKey().use { key ->
            val stego = MessageEnvelope()
            val cover = "direct-text-v1".toCharArray()
            val direct = EnhancedText.seal(sample, key, aes, none)
            val hidden = stego.seal(cover, sample, key, aes, none)
            assertThrows(MessageFailure::class.java) { stego.open(cover, decode(direct), key) }
            assertThrows(MessageFailure::class.java) { EnhancedText.open(encode(hidden), key, none) }
        }
    }

    private fun decode(text: String) = Base64.getUrlDecoder().decode(text.substringAfter('.'))
    private fun encode(bytes: ByteArray) = "ZIE1." + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
