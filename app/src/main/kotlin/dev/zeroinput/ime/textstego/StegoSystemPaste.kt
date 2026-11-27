package dev.zeroinput.ime.textstego

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import dev.zeroinput.ime.ui.StegoField

/** User-triggered plain-text read only. Never observes, coerces URI/Intent data, or writes. */
internal class StegoSystemPaste(context: Context) {
    private val manager = context.getSystemService(ClipboardManager::class.java)
    private val settings = dev.zeroinput.ime.settings.SettingsRepository(context)

    fun read(field: StegoField, isCurrent: () -> Boolean): String? {
        val max = StegoPastePolicy.maxChars(field)
        if (max == 0 || !settings.stegoDefaults.systemPaste || !isCurrent()) return null
        return try {
            val value = plainText(manager?.primaryClip ?: return null, field) ?: return null
            if (!isCurrent() || !settings.stegoDefaults.systemPaste) null else value
        } catch (_: RuntimeException) { null }
    }

    companion object {
        internal fun plainText(clip: ClipData, field: StegoField): String? {
            if (clip.itemCount != 1 || !clip.description.hasMimeType("text/plain")) return null
            val item = clip.getItemAt(0)
            if (item.uri != null || item.intent != null) return null
            val text = item.text ?: return null
            if (text.length !in 1..StegoPastePolicy.maxChars(field)) return null
            return text.toString().takeIf { StegoPastePolicy.accepts(field, it) }
        }
    }
}
