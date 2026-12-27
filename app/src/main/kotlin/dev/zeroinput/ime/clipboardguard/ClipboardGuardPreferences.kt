package dev.zeroinput.ime.clipboardguard

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

internal class ClipboardGuardPreferences(private val preferences: SharedPreferences) : AutoCloseable {
    constructor(context: Context) : this(context.getSharedPreferences("clipboard-guard-settings", Context.MODE_PRIVATE))

    private val lock = Any()
    private val revision = AtomicLong()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var cachedOptions: ClipboardGuardOptions? = null
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        val changed = synchronized(lock) {
            val current = readOptions()
            if (cachedOptions == current) false else {
                revision.incrementAndGet()
                cachedOptions = current
                true
            }
        }
        if (changed) listeners.forEach { it() }
    }

    init { preferences.registerOnSharedPreferenceChangeListener(preferenceListener) }

    var options: ClipboardGuardOptions
        get() = snapshot().first
        set(value) { update(null) { value } }

    fun enableOverlayIfCurrent(expected: Long): Boolean = update(expected) { it.copy(overlayReminder = true) }

    fun replaceIfCurrent(expected: Long, value: ClipboardGuardOptions): Boolean = update(expected) { value }

    private fun update(expected: Long?, change: (ClipboardGuardOptions) -> ClipboardGuardOptions): Boolean {
        synchronized(lock) {
            if (expected != null && revision.get() != expected) return false
            val current = cachedOptions ?: readOptions().also { cachedOptions = it }
            val options = change(current).normalized()
            if (options == current) return true
            // Invalidate active leases before publishing the new settings.
            revision.incrementAndGet()
            cachedOptions = options
            preferences.edit {
                putBoolean("foreground-import", options.foregroundImport)
                putBoolean("listening", options.listening)
                putBoolean("keyboard-reminder", options.keyboardReminder)
                putBoolean("notification-reminder", options.notificationReminder)
                putString("clear-mode", options.clearMode.name)
                putBoolean("authenticate", options.authenticate)
                putBoolean("overlay-reminder", options.overlayReminder)
                putString("overlay-position", options.overlayPosition.name)
                putInt("overlay-seconds", options.overlaySeconds)
            }
        }
        listeners.forEach { it() }
        return true
    }

    fun revision(): Long = revision.get()

    fun snapshot(): Pair<ClipboardGuardOptions, Long> = synchronized(lock) {
        val current = cachedOptions ?: readOptions().also { cachedOptions = it }
        current to revision.get()
    }

    fun observe(changed: () -> Unit): AutoCloseable {
        listeners += changed
        return AutoCloseable { listeners -= changed }
    }

    private fun readOptions(): ClipboardGuardOptions {
        val snapshot = preferences.all
        return ClipboardGuardOptions(
            foregroundImport = snapshot["foreground-import"] as? Boolean ?: false,
            listening = snapshot["listening"] as? Boolean ?: false,
            keyboardReminder = snapshot["keyboard-reminder"] as? Boolean ?: false,
            notificationReminder = snapshot["notification-reminder"] as? Boolean ?: false,
            clearMode = ClipboardClearMode.entries.firstOrNull { it.name == snapshot["clear-mode"] }
                ?: ClipboardClearMode.NONE,
            authenticate = snapshot["authenticate"] as? Boolean ?: false,
            overlayReminder = snapshot["overlay-reminder"] as? Boolean ?: false,
            overlayPosition = ClipboardOverlayPosition.entries.firstOrNull { it.name == snapshot["overlay-position"] }
                ?: ClipboardOverlayPosition.TOP,
            overlaySeconds = snapshot["overlay-seconds"] as? Int ?: 5,
        ).normalized()
    }

    override fun close() {
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        listeners.clear()
    }
}
