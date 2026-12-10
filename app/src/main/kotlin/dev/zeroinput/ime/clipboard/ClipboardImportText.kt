package dev.zeroinput.ime.clipboard

import android.os.SystemClock
import dev.zeroinput.ime.core.stego.StegoCarrierCodec
import dev.zeroinput.userdata.SecureClipboardVault

/** Shared validation for explicit text imports; owns characters and drops spans. */
internal object ClipboardImportText {
    fun parse(value: CharSequence, allowsAiImport: Boolean = false,
              now: () -> Long = SystemClock::elapsedRealtime): ClipboardImportRequest? {
        val chars = characters(value) ?: return null
        val carrier = StegoCarrierCodec.hasMarker(value)
        return ClipboardImportRequest(chars, allowsAiImport && !carrier, carrier, now)
    }

    fun characters(value: CharSequence): CharArray? {
        if (value.length !in 1..SecureClipboardVault.MAX_VALUE_LENGTH) return null
        if (value.isBlank() || value.any { it == '\u0000' }) return null
        var index = 0
        while (index < value.length) {
            val character = value[index++]
            if (character.isHighSurrogate()) {
                if (index == value.length || !value[index++].isLowSurrogate()) return null
            } else if (character.isLowSurrogate()) return null
        }
        return CharArray(value.length) { value[it] }
    }
}
