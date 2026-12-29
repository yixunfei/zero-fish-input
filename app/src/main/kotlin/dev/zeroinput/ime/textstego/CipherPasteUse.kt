package dev.zeroinput.ime.textstego

import dev.zeroinput.ime.ui.CipherFormat
import dev.zeroinput.ime.ui.StegoField
import dev.zeroinput.security.message.MessageCredentialMode

/** The authenticated selection is for exactly one body field, never a credential. */
internal data class CipherPasteUse(val format: CipherFormat, val mode: MessageCredentialMode, val decrypt: Boolean) {
    val target get() = if (decrypt) StegoField.CARRIER else StegoField.SECRET
}

internal fun CipherFileUse.pasteUse() = CipherPasteUse(format, mode, decrypt)
