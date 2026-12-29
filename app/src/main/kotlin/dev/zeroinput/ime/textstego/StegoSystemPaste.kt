package dev.zeroinput.ime.textstego

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import dev.zeroinput.ime.input.isPrivateDraftDeviceAvailable
import dev.zeroinput.ime.ui.StegoField
import java.lang.ref.WeakReference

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
        /** The worker only holds a weak workspace. Closing the operation wipes a waiting result. */
        fun <T : Any> enqueue(
            context: Context, field: StegoField, lease: StegoCryptoOperation, main: Handler,
            owner: WeakReference<T>, valid: () -> Boolean,
            complete: (T, StegoCryptoOperation, StegoField) -> Unit,
        ) {
            StegoSourceWorker.executor.execute {
                val delivery = StegoDelivery()
                delivery.compute {
                    delivery.result = StegoSystemPaste(context).read(field) {
                        lease.current() && valid() && isPrivateDraftDeviceAvailable(context)
                    }?.toCharArray()
                }
                lease.offer(delivery)
                if (!main.post { owner.get()?.let { complete(it, lease, field) } ?: lease.close() }) lease.close()
            }
        }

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
