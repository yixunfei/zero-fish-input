package dev.zeroinput.security.message

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.MessageDigest

/** Public inputs shared with the host-only section transport. No model or codec is loaded here. */
class PublicRollingEnvelopeTest {
    private val phrase = "public fixture passphrase"
    private val publicMessages = mapOf(
        1 to "A",
        28 to "请在图书馆门口集合.",
        29 to "请在图书馆门口集合OK",
        92 to "公开样例仅供测试，会议安排在星期五上午，请在图书馆门口集合。OK",
    )

    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun publicEnvelopeAndArgonRootsAgreeAtBothPaddingBoundaries() {
        val rows = requireNotNull(javaClass.getResourceAsStream("/message/rolling-public-v1.txt"))
            .bufferedReader().use { it.readLines() }.filterNot { it.startsWith('#') }
        assertEquals(publicMessages.keys.toList(), rows.map { it.substringBefore(',').toInt() })
        val crypto = MessageEnvelope()
        for (line in rows) {
            val fields = line.split(',')
            assertEquals(6, fields.size)
            val length = fields[0].toInt()
            val message = publicMessages.getValue(length)
            assertEquals(length, message.encodeToByteArray().size)
            val salt = bytes(fields[1])
            assertArrayEquals(bytes(fields[2]), MessageKeys.argon(phrase.encodeToByteArray(), salt, MessageKdf.STANDARD))
            val cover = fields[3].toCharArray()
            val envelope = bytes(fields[4])
            assertEquals(if (length <= 28) 162 else 226, envelope.size)
            MessageCredential(MessageCredentialMode.PASSPHRASE, phrase.toCharArray()).use { credential ->
                assertArrayEquals(message.toCharArray(), crypto.open(cover, envelope, credential) { it == MessageKdf.STANDARD })
                assertThrows(MessageFailure::class.java) { crypto.open(cover.reversedArray(), envelope, credential) }
            }
            MessageCredential(MessageCredentialMode.PASSPHRASE, "another public phrase".toCharArray()).use { wrong ->
                assertThrows(MessageFailure::class.java) { crypto.open(cover, envelope, wrong) }
            }
        }
    }

    @Test fun recordedMandarinCarrierOpensOnlyWithTheBoundContextAndPublicPassphrase() {
        val fields = requireNotNull(javaClass.getResourceAsStream("/message/mandarin-context-v1.txt"))
            .bufferedReader().use { it.readLines() }.single { !it.startsWith('#') }.split(',')
        assertEquals(6, fields.size)
        assertEquals("25", fields[0])
        val salt = bytes(fields[1])
        assertArrayEquals(bytes(fields[2]), MessageKeys.argon(phrase.encodeToByteArray(), salt, MessageKdf.STANDARD))
        val cover = fields[3].toCharArray()
        val envelope = bytes(fields[4])
        assertEquals(162, envelope.size)
        val crypto = MessageEnvelope()
        MessageCredential(MessageCredentialMode.PASSPHRASE, phrase.toCharArray()).use { credential ->
            val payload = crypto.openPayload(cover, envelope, credential) { it == MessageKdf.STANDARD }
            try {
                assertEquals(25, payload.size)
                assertArrayEquals(bytes("54e37ee8d6b2006576595054a48b4b06596fca515a11d7d78be6740004404891"),
                    MessageDigest.getInstance("SHA-256").digest(payload))
            } finally { payload.fill(0) }
            val edited = envelope.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
            assertThrows(MessageFailure::class.java) { crypto.open(cover, edited, credential) }
            assertThrows(MessageFailure::class.java) { crypto.open(cover.reversedArray(), envelope, credential) }
        }
        MessageCredential(MessageCredentialMode.PASSPHRASE, "different public fixture passphrase".toCharArray()).use {
            assertThrows(MessageFailure::class.java) { crypto.open(cover, envelope, it) }
        }
    }

    @Test fun emptyPayloadIsInvalidAndNinetyThreeBytesWouldRequireAnotherFrame() {
        val crypto = MessageEnvelope()
        val cover = "public fixture".toCharArray()
        MessageCredential(MessageCredentialMode.PASSPHRASE, phrase.toCharArray()).use { credential ->
            assertThrows(MessageFailure::class.java) { crypto.seal(cover, charArrayOf(), credential) }
            assertEquals(290, crypto.seal(cover, CharArray(93) { 'x' }, credential).size)
        }
    }
}
