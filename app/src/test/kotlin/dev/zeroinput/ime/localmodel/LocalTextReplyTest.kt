package dev.zeroinput.ime.localmodel

import dev.zeroinput.ai.api.AiProviderError
import dev.zeroinput.ime.ui.R as UiR
import dev.zeroinput.ime.ui.aiErrorMessage
import java.nio.charset.CharacterCodingException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalTextReplyTest {
    @Test fun naturalEndDecodesOnlyTheCompleteBytesAndWipesTheBuffer() {
        val reply = " 好 ".toByteArray()
        lateinit var buffer: ByteArray
        val result = readLocalReply { bytes ->
            buffer = bytes
            reply.copyInto(bytes)
            bytes[reply.size] = 0xe4.toByte()
            reply.size
        }
        assertEquals("好", result)
        assertTrue(buffer.all { it == 0.toByte() })
    }

    @Test fun outputLimitRejectsWholeAndSplitCharactersBeforeDecoding() {
        val text = "a好".toByteArray()
        for (end in 1..text.size) {
            lateinit var buffer: ByteArray
            val failure = assertThrows(AiProviderError.LocalOutputLimit::class.java) {
                readLocalReply { bytes ->
                    buffer = bytes
                    text.copyInto(bytes, endIndex = end)
                    -2
                }
            }
            assertEquals(UiR.string.ai_local_output_limit, aiErrorMessage(failure))
            assertTrue(buffer.all { it == 0.toByte() })
        }
    }

    @Test fun inputOverflowFailureAndMalformedCompletedTextRemainDistinct() {
        assertThrows(AiProviderError.LocalInputLimit::class.java) { readLocalReply { -1 } }
        assertNull(readLocalReply { 0 })
        assertNull(readLocalReply { it.size + 1 })
        assertThrows(CharacterCodingException::class.java) {
            readLocalReply { bytes -> bytes[0] = 0xe4.toByte(); 1 }
        }
    }
}
