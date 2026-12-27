package dev.zeroinput.ime.clipboardguard

import android.content.Context
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ClipboardGuardPreferencesTest {
    @Test fun overlayApprovalCannotRestoreAutomaticCleanupOrSurviveASettingsRoundTrip() {
        val context = RuntimeEnvironment.getApplication() as Context
        ClipboardGuardPreferences(context).use { prefs ->
            val automatic = ClipboardGuardOptions(listening = true, clearMode = ClipboardClearMode.AUTOMATIC)
            prefs.options = automatic
            val old = prefs.revision()
            val guarded = automatic.copy(clearMode = ClipboardClearMode.CONFIRM, foregroundImport = true, authenticate = true)
            prefs.options = guarded
            assertFalse(prefs.enableOverlayIfCurrent(old))
            assertEquals(guarded, prefs.options)
            prefs.options = automatic
            assertFalse(prefs.enableOverlayIfCurrent(old))
            prefs.options = guarded
            assertTrue(prefs.enableOverlayIfCurrent(prefs.revision()))
            assertEquals(guarded.copy(overlayReminder = true), prefs.options)
        }
    }

    @Test fun cachedOptionsTrackLocalAndDirectPreferenceChangesByRevision() {
        val context = RuntimeEnvironment.getApplication() as Context
        val file = context.getSharedPreferences("guard-review-${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val preferences = ClipboardGuardPreferences(file)
        var changes = 0
        val observer = preferences.observe { changes++ }
        try {
            val initialRevision = preferences.revision()
            preferences.options = ClipboardGuardOptions(listening = true, keyboardReminder = true)
            val configured = preferences.options
            assertTrue(configured.listening)
            assertTrue(configured.keyboardReminder)
            assertTrue(preferences.revision() > initialRevision)

            val configuredRevision = preferences.revision()
            file.edit().putBoolean("listening", false).apply()
            assertTrue(preferences.revision() > configuredRevision)
            assertFalse(preferences.options.listening)
            assertTrue(changes > 0)
        } finally {
            observer.close()
            preferences.close()
            file.edit().clear().apply()
        }
    }
}
