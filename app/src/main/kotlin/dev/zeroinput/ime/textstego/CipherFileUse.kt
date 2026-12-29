package dev.zeroinput.ime.textstego

import dev.zeroinput.ime.ui.CipherFormat
import dev.zeroinput.security.message.MessageCredentialMode

/** Nonsecret options carried across an explicit document-picker detour. */
internal data class CipherFileUse(val format: CipherFormat, val mode: MessageCredentialMode, val decrypt: Boolean) {
    val supported: Boolean get() = when (format) {
        CipherFormat.ENHANCED -> mode.file
        CipherFormat.XIANYU -> mode == MessageCredentialMode.KEY_FILE || mode == MessageCredentialMode.PASSPHRASE_FILE
        CipherFormat.JWE -> false
    }
}
