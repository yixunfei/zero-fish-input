package dev.zeroinput.ime.textstego

import dev.zeroinput.ime.ui.CipherFormat
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.security.message.*
import org.junit.Assert.*
import org.junit.Test

class CipherOptionsTest {
    @Test fun credentialsCountExactUtf8AndRejectTruncationUntilExplicitCorrection() {
        val value = CipherCredential()
        value.edit(KeyboardAction.LiteralText("文".repeat(340) + "🧭"))
        assertFalse(value.blocked)
        assertEquals(342, value.value().length)
        value.edit(KeyboardAction.Space)
        assertTrue(value.blocked)
        value.edit(KeyboardAction.Backspace)
        assertFalse(value.blocked)
        assertEquals(342, value.value().length)
        value.edit(KeyboardAction.Backspace)
        assertEquals(340, value.value().length)
        value.edit(KeyboardAction.LiteralText("\ud800"))
        assertTrue(value.blocked)
        val current = value.value()
        value.clear()
        assertTrue(current.all { it == '\u0000' })
        assertFalse(value.blocked)
        assertTrue(value.value().isEmpty())
    }

    @Test fun eachFormatAllowsOnlyItsOwnCredentialsAndDerivation() {
        for (format in CipherFormat.entries) {
            assertFalse(format.supports(MessageCredentialMode.LOCAL_BIOMETRIC_PASSWORD))
            assertTrue(format.supports(MessageCredentialMode.PASSPHRASE))
            val options = CipherOptions().also { it.format = format }
            assertEquals(format == CipherFormat.JWE, options.kdf == MessageKdf.NONE)
            assertEquals(format != CipherFormat.JWE, format.supports(MessageCredentialMode.KEY_FILE))
            options.mode = MessageCredentialMode.KEY_FILE
            assertEquals(format == CipherFormat.XIANYU, options.kdf == MessageKdf.STANDARD)
            assertEquals(format == CipherFormat.ENHANCED, format.supports(MessageCredentialMode.RANDOM_KEY_FILE))
        }
        assertEquals(listOf(256, 512, 1024, 2048), CipherOptions.bits)
        assertEquals(MessageCipher.entries.toSet(), CipherOptions.presets.filter { it.size == 1 }.map { it.single().cipher }.toSet())
        for (preset in CipherOptions.presets) {
            assertEquals(preset.size, preset.map { it.cipher }.distinct().size)
            assertTrue(preset.all { it.bits in it.cipher.keyBits })
        }
    }

    @Test fun fileFactorsCannotReachJweAndRejectedRequestsWipeEveryOwnedBuffer() {
        val body = charArrayOf('t')
        val password = charArrayOf('x')
        val file = ByteArray(32) { 1 }
        val result = StegoDelivery()
        CipherRequest(CipherFormat.JWE, MessageCredentialMode.PASSPHRASE_FILE, MessageKdf.NONE,
            CipherOptions.presets.first(), XianyuSuite.AES, false, body, password, file).use {
            result.compute { it.process(result) }
        }
        assertNull(result.encoded)
        assertNull(result.result)
        assertTrue(body.all { it == '\u0000' } && password.all { it == '\u0000' } && file.all { it == 0.toByte() })
    }
}
