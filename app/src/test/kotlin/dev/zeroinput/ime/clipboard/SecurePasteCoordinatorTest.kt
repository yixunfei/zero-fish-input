package dev.zeroinput.ime.clipboard

import android.app.Application
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import android.provider.Settings
import dev.zeroinput.ime.ZeroInputService
import dev.zeroinput.ime.auth.AuthenticationBroker
import dev.zeroinput.ime.auth.SecureClipboardUnlockActivity
import dev.zeroinput.ime.settings.SettingsRepository
import dev.zeroinput.security.AuthenticationGrant
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.SecureClipboardVault
import java.time.Duration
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
    @Test fun aLateGrantUsesTheOriginalDeadlineEvenIfTheExpiryRunnableHasNotRun() {
        val source = PasteEditorIdentity("dev.example.fixture", 1, 1)
        val grant = AuthenticationGrant.afterSuccessfulSystemAuthentication()
        var now = grant.deadlineMillis - 28_000L
        val consent = SecurePasteConsent("fixture", source, 0L) { now }
        assertTrue(consent.authorize(grant))
        assertTrue(consent.bind(1L, source))
        now = grant.deadlineMillis - 1
        assertTrue(consent.ready(1L))
        now++
        assertFalse(consent.ready(1L))
        assertTrue(consent.confirm(1L) == null)
        assertFalse(SecurePasteConsent("fixture", source, 0L) { now }.authorize(grant))
    }

    @Test fun delayedAuthenticationHandoffShortensTheVisibleConfirmationUntilFreshAuthentication() {
        val app = RuntimeEnvironment.getApplication()
        val preferences = SettingsRepository(app).apply { secureClipboardEnabled = true }
        Settings.Secure.putString(app.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD,
            ComponentName(app, ZeroInputService::class.java).flattenToString())
        val context = object : ContextWrapper(app) {
            lateinit var requestId: String
            override fun startActivity(intent: Intent) {
                requestId = checkNotNull(intent.getStringExtra(SecureClipboardUnlockActivity.EXTRA_REQUEST_ID))
            }
        }
        val source = PasteEditorIdentity("dev.example.fixture", 1, 1)
        val loop = shadowOf(Looper.getMainLooper())
        SecurePasteCoordinator(context, preferences, SecureClipboardVault(Store(), Store())).use { coordinator ->
            val visible = mutableListOf<Boolean>()
            coordinator.observe { visible += coordinator.inProgress }
            coordinator.request("fixture", source)
            val grant = AuthenticationGrant.afterSuccessfulSystemAuthentication()
            loop.idleFor(Duration.ofSeconds(2))
            AuthenticationBroker.complete(context.requestId, grant)
            loop.idle()
            assertTrue(coordinator.bind(1L, source))
            loop.idleFor(Duration.ofMillis(27_999))
            assertTrue(coordinator.inProgress)
            loop.idleFor(Duration.ofMillis(1))
            assertFalse(coordinator.inProgress)
            assertEquals(listOf(true, false), visible)
            assertTrue(coordinator.confirm(1L, source) == null)

            coordinator.request("fixture", source)
            val fresh = AuthenticationGrant.afterSuccessfulSystemAuthentication()
            AuthenticationBroker.complete(context.requestId, fresh)
            loop.idle()
            assertTrue(coordinator.bind(2L, source))
            assertTrue(coordinator.confirm(2L, source)?.grant === fresh)
        }
    }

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
