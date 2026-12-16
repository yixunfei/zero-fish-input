package dev.zeroinput.ime.clipboard

import android.app.Application
import android.content.ComponentName
import android.os.Looper
import android.provider.Settings
import dev.zeroinput.ime.ZeroInputService
import dev.zeroinput.ime.settings.SettingsRepository
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.SecureClipboardVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class SecurePasteCoordinatorTest {
    @Test fun confirmedPasteStillRequiresTheSelectedImeAnEnabledVaultAndTheSameGeneration() {
        val app = RuntimeEnvironment.getApplication()
        val settings = SettingsRepository(app).apply { secureClipboardEnabled = true }
        val vault = SecureClipboardVault(Store(), Store())
        val generation = vault.captureGeneration()
        val inputMethod = ComponentName(app, ZeroInputService::class.java).flattenToString()
        fun select(value: String) = Settings.Secure.putString(app.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD, value)
        SecurePasteCoordinator(app, settings, vault).use { coordinator ->
            select(inputMethod)
            assertTrue(coordinator.allowsPaste(generation))
            select("dev.example.fixture/.OtherKeyboard")
            assertFalse(coordinator.allowsPaste(generation))
            select(inputMethod)
            settings.secureClipboardEnabled = false
            assertFalse(coordinator.allowsPaste(generation))
            settings.secureClipboardEnabled = true
            vault.purge()
            assertFalse(coordinator.allowsPaste(generation))
        }
    }

    @Test fun purgingPostsRevocationOnMainAndContinuesPastAFailingObserver() {
        val app = RuntimeEnvironment.getApplication()
        val preferences = SettingsRepository(app).apply { secureClipboardEnabled = true }
        Settings.Secure.putString(app.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD,
            ComponentName(app, ZeroInputService::class.java).flattenToString())
        val body = Store()
        val index = Store()
        val vault = SecureClipboardVault(body, index)
        SecurePasteCoordinator(app, preferences, vault).use { coordinator ->
            val callbacks = mutableListOf<Looper?>()
            coordinator.observe { error("Fixture observer failure") }
            coordinator.observe { callbacks += Looper.myLooper() }
            coordinator.request("fixture", PasteEditorIdentity("dev.example.fixture", 1, 1))
            assertTrue(coordinator.inProgress)
            Thread { vault.purge(); coordinator.cancelRevoked() }.apply { start(); join() }
            assertEquals(1, body.deletions)
            assertEquals(1, index.deletions)
            assertTrue(callbacks.isEmpty())
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(coordinator.inProgress)
            assertEquals(listOf(Looper.getMainLooper()), callbacks)
        }
    }

    private class Store : EncryptedStore {
        var deletions = 0
        override fun read(): ByteArray? = null
        override fun write(plaintext: ByteArray) = error("Fixture is empty")
        override fun delete(deleteKey: Boolean) { deletions++ }
    }
}
