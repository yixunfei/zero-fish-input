package dev.zeroinput.ime.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

/** One platform acquisition, on the private page's worker. */
internal class ForegroundClipboardImportReader(context: Context) {
    private val manager = context.applicationContext.getSystemService(ClipboardManager::class.java)

    fun read(permit: ImportReadPermit): VaultImportSample? = permit.acquire {
        val clip = manager?.primaryClip
        if (clip != null && permit.current()) sample(clip) else null
    }

    companion object {
        internal fun sample(clip: ClipData): VaultImportSample? {
            if (clip.itemCount != 1 || !clip.description.hasMimeType("text/plain")) return null
            val item = clip.getItemAt(0)
            if (item.uri != null || item.intent != null) return null
            val value = item.text ?: return null
            val timestamp = clip.description.timestamp.takeIf { it > 0 }
            return ClipboardImportText.characters(value)?.let { VaultImportSample(it, timestamp) }
        }
    }
}
