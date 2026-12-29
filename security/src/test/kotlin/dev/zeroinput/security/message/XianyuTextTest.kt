package dev.zeroinput.security.message

import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class XianyuTextTest {
    private val kdf = MessageKdf.STANDARD
    private val message = "  public sample\r\n e\u0301 \uD83C\uDF0F\t".toCharArray()
    private val fileDigest = hash(ByteArray(64) { it.toByte() })
    private val random = SecureRandom()

    private fun denied(action: () -> Unit) {
        val failure = assertThrows(MessageFailure::class.java, action)
        assertEquals("Message operation failed", failure.message)
        assertNull(failure.cause)
    }

    @Test fun sevenLayersRequireBothFactorsAndNormalizeOnlyTheCredential() {
        val pass = "e\u0301".toCharArray()
        val encoded = XianyuText.seal(message, pass, XianyuSuite.SEVEN, kdf, fileDigest)
        assertEquals(kdf, XianyuText.inspect(encoded))
        val normalized = charArrayOf('\u00e9')
        assertTrue(message.contentEquals(XianyuText.open(encoded, normalized, kdf, fileDigest)))
        denied { XianyuText.open(encoded, pass, kdf) }
        denied { XianyuText.open(encoded, charArrayOf(), kdf, fileDigest) }
        denied { XianyuText.open(encoded, pass, kdf, hash(ByteArray(64))) }
        denied { XianyuText.open(encoded, pass, MessageKdf.INCREASED, fileDigest) }
    }

    @Test fun singleFileAndPasswordOnlyAllowExactUtf8BoundaryAndRegenerateTheSalt() {
        val data = CharArray(MessageLimits.SECRET_BYTES) { 'A' }
        val empty = charArrayOf()
        val first = XianyuText.seal(data, empty, XianyuSuite.AES, kdf, fileDigest)
        val second = XianyuText.seal(data, empty, XianyuSuite.AES, kdf, fileDigest)
        fun salt(text: String) = Base64.getDecoder().decode(text).copyOfRange(22, 38)
        assertFalse(salt(first).contentEquals(salt(second)))
        assertTrue(data.contentEquals(XianyuText.open(first, empty, kdf, fileDigest)))
        val password = charArrayOf('x')
        val third = XianyuText.seal(message, password, XianyuSuite.XCHACHA20, kdf)
        assertTrue(message.contentEquals(XianyuText.open(third, password, kdf)))
        denied { XianyuText.open(third, charArrayOf('y'), kdf) }
    }

    @Test fun rejectMissingFactorsInvalidUtf8AndOutOfRangeInputs() {
        val empty = charArrayOf()
        fun seal(plain: CharArray, pass: CharArray, file: ByteArray? = null) =
            XianyuText.seal(plain, pass, XianyuSuite.AES, kdf, file)
        denied { seal(empty, message) }
        denied { seal(message, empty) }
        denied { seal(message, message, ByteArray(31)) }
        denied { seal(message, message, ByteArray(33)) }
        denied { seal(message, CharArray(1025) { 'a' }) }
        denied { seal(message, charArrayOf('\u0000')) }
        denied { seal(message, charArrayOf('\ud800')) }
        denied { seal(CharArray(683) { '\u6587' }, message) }
        denied { seal(charArrayOf('\udc00'), message) }
        denied { XianyuText.seal(message, message, XianyuSuite.AES, MessageKdf.NONE) }
    }

    @Test fun strictPublicHeaderRejectsUnknownCostsAndLengthsAndTamperingCannotRevealText() {
        val encoded = XianyuText.seal(message, message, XianyuSuite.AES, kdf)
        val bytes = Base64.getDecoder().decode(encoded)
        fun mutate(action: (ByteBuffer) -> Unit): String {
            val buffer = ByteBuffer.wrap(bytes.copyOf())
            action(buffer)
            return Base64.getEncoder().encodeToString(buffer.array())
        }
        for (offset in listOf(0, 8, 9, 13, 17, 21, 38, 51))
            denied { XianyuText.inspect(mutate { it.put(offset, 127) }) }
        denied { XianyuText.inspect("A".repeat(8196)) }
        denied { XianyuText.inspect(encoded.dropLast(1)) }
        denied { XianyuText.inspect(encoded.removeRange(0, 4)) }
        denied { XianyuText.inspect(mutate { it.putInt(51, -1) }) }
        denied { XianyuText.inspect(mutate { it.putInt(51, Int.MAX_VALUE) }) }
        val stronger = mutate { it.putInt(9, 131072).putInt(17, 2) }
        assertEquals(MessageKdf.INCREASED, XianyuText.inspect(stronger))
        denied { XianyuText.open(stronger, message, kdf) }
        for (offset in listOf(22, 39, 55, bytes.lastIndex)) {
            val changed = mutate { it.put(offset, (it.get(offset).toInt() xor 1).toByte()) }
            denied { XianyuText.open(changed, message, kdf) }
        }
        denied { XianyuText.open(encoded.dropLast(4), message, kdf) }
    }

    @Test fun metadataChecksEveryPresetAndRejectsDuplicatedOrUnexpectedFields() {
        val root = ByteArray(64).also(random::nextBytes)
        val salt = ByteArray(16).also(random::nextBytes)
        val profile = XianyuProfile.STANDARD
        fun verify(plan: XianyuPlan, valid: Boolean) {
            val body = ByteArray(100 + 16 * plan.stages.size).also(random::nextBytes)
            val mac = XianyuKeys.mac(root, plan.macAlgorithm, plan.associatedData(salt), body)
            val metadata = plan.metadata(100, mac)
            fun parse(raw: ByteArray) = XianyuPlan.authenticate(raw, profile, root, salt, body)
            if (valid) {
                assertTrue(parse(metadata).associatedData(salt).contentEquals(plan.associatedData(salt)))
                denied { parse(metadata + byteArrayOf(0)) }
                denied { parse(String(metadata).replace("text_message.txt", "other.txt").toByteArray()) }
                denied { parse(String(metadata).replace("\"keyBits\":256", "\"keyBits\":256,\"keyBits\":256").toByteArray()) }
            } else denied { parse(metadata) }
        }
        fun stage(cipher: XianyuCipher) = XianyuStage(cipher, ByteArray(cipher.nonceBytes).also(random::nextBytes))
        try {
            assertEquals(17, XianyuSuite.entries.distinctBy { it.id }.size)
            for (suite in XianyuSuite.entries) {
                verify(XianyuPlan(suite.id, profile, suite.ciphers.map(::stage)), true)
            }
            val stages = XianyuCipher.entries.reversed().map(::stage)
            for (mac in listOf("sha256", "sm3", "whirlpool")) {
                verify(XianyuPlan("custom_cascade", profile, stages, mac), true)
            }
            verify(XianyuPlan("custom_cascade", profile, listOf(stages.first(), stages.first())), false)
            verify(XianyuPlan("unknown", profile, stages), false)
            verify(XianyuPlan(XianyuSuite.SEVEN.id, profile, stages), false)
            denied { XianyuPlan.authenticate(ByteArray(1000) { 91 }, profile, root, salt, ByteArray(80)) }
        } finally { root.fill(0) }
    }
}
