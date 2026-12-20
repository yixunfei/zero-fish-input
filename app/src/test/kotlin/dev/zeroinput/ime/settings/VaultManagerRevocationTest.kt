package dev.zeroinput.ime.settings

import android.os.Looper
import androidx.recyclerview.widget.RecyclerView
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.auth.AuthenticationBroker
import dev.zeroinput.ime.auth.SecureClipboardUnlockActivity
import dev.zeroinput.security.AuthenticationGrant
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.SecureClipboardVault
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class VaultManagerRevocationTest {
    private class Memory : EncryptedStore {
        var bytes: ByteArray? = null
        override fun read() = bytes?.copyOf()
        override fun write(plaintext: ByteArray) { bytes = plaintext.copyOf() }
        override fun delete(deleteKey: Boolean) { bytes = null }
    }

    private fun grant() = AuthenticationGrant.afterSuccessfulSystemAuthentication()

    @Test fun purgeBeforeMainDeliveryNeverPublishesTheOldList() = verify(false) { vault, _ -> vault.purge() }
    @Test fun purgeRevokesRenderedLabelsAndDialog() = verify(true) { vault, _ -> vault.purge() }
    @Test fun singleRemovalRevokesTheEntirePriorList() = verify(true) { vault, id -> vault.remove(id, grant()) }
    @Test fun disablingWhileVisibleDropsLabelsButKeepsTheVault() = verify(true) { vault, _ ->
        (RuntimeEnvironment.getApplication() as ZeroInputApplication).graph.settings.secureClipboardEnabled = false
        assertEquals(2, vault.count())
    }

    @Test fun disablingBeforeInitialGrantInvalidatesEvenAnAlreadyQueuedSuccess() =
        firstGrant(disable = true, queueSuccess = true)

    @Test fun reopeningCannotReviveInitialGrantAndFreshAuthenticationStillWorks() =
        firstGrant(disable = true, reopen = true)

    @Test fun clearingBeforeInitialGrantInvalidatesIt() = firstGrant(purge = true)

    @Test fun unrelatedSettingsDoNotCancelTheCurrentGrant() = firstGrant()

    @Test fun authenticatedFirstEnableStillLoadsTheList() = firstGrant(enable = true)

    private fun firstGrant(
        disable: Boolean = false, reopen: Boolean = false, queueSuccess: Boolean = false,
        purge: Boolean = false, enable: Boolean = false,
    ) {
        val graph = (RuntimeEnvironment.getApplication() as ZeroInputApplication).graph
        val slot = graph.javaClass.getDeclaredField("secureClipboard").apply { isAccessible = true }
        val previous = slot.get(graph)
        val vault = SecureClipboardVault(Memory(), Memory())
        slot.set(graph, vault)
        vault.add("fixture", "fixture", grant())
        val main = shadowOf(Looper.getMainLooper())
        graph.settings.secureClipboardEnabled = !enable
        main.idle()
        val type = SecureClipboardManagerActivity::class.java
        val page = Robolectric.buildActivity(type).setup()
        try {
            val activity = page.get()
            activity.onWindowFocusChanged(true)
            if (enable) type.getDeclaredMethod("enableAndOpen").apply { isAccessible = true }.invoke(activity)
            fun requestId() = checkNotNull(shadowOf(activity).nextStartedActivity
                .getStringExtra(SecureClipboardUnlockActivity.EXTRA_REQUEST_ID))
            val worker = type.getDeclaredField("worker").apply { isAccessible = true }.get(activity) as ExecutorService
            fun rows(): Int {
                main.idle()
                worker.submit {}.get(5, TimeUnit.SECONDS)
                main.idle()
                return (type.getDeclaredField("metadata").apply { isAccessible = true }.get(activity) as List<*>).size
            }
            val id = requestId()
            if (queueSuccess) AuthenticationBroker.complete(id, grant())
            if (disable) graph.settings.secureClipboardEnabled = false
            if (purge) {
                vault.purge()
                vault.add("replacement", "fixture", grant())
            }
            graph.settings.soundEffectsEnabled = !graph.settings.soundEffectsEnabled
            main.idle()
            if (reopen) graph.settings.secureClipboardEnabled = true
            AuthenticationBroker.complete(id, grant())
            assertEquals(if (disable || purge) 0 else 1, rows())
            assertEquals(!disable || reopen, graph.settings.secureClipboardEnabled)
            if (reopen) {
                val screen = type.getDeclaredField("screen").apply { isAccessible = true }.get(activity) as SecureClipboardManagerView
                screen.onReloadRequested()
                AuthenticationBroker.complete(requestId(), grant())
                assertEquals(1, rows())
            }
        } finally {
            page.pause().stop().destroy()
            slot.set(graph, previous)
        }
    }

    private fun verify(renderFirst: Boolean, revoke: (SecureClipboardVault, String) -> Unit) {
        val graph = (RuntimeEnvironment.getApplication() as ZeroInputApplication).graph
        val slot = graph.javaClass.getDeclaredField("secureClipboard").apply { isAccessible = true }
        val previous = slot.get(graph)
        val vault = SecureClipboardVault(Memory(), Memory())
        slot.set(graph, vault)
        val item = vault.add("fixture", "fixture", grant())
        vault.add("second", "second", grant())
        val type = SecureClipboardManagerActivity::class.java
        val page = Robolectric.buildActivity(type).setup()
        try {
            val activity = page.get()
            val main = shadowOf(Looper.getMainLooper())
            graph.settings.secureClipboardEnabled = true
            val screen = type.getDeclaredField("screen").apply { isAccessible = true }.get(activity) as SecureClipboardManagerView
            val list = screen.javaClass.getDeclaredField("list").apply { isAccessible = true }.get(screen) as RecyclerView
            val worker = type.getDeclaredField("worker").apply { isAccessible = true }.get(activity) as ExecutorService
            type.getDeclaredMethod("loadMetadata", AuthenticationGrant::class.java, Long::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(activity, grant(), vault.captureGeneration())
            worker.submit {}.get(5, TimeUnit.SECONDS)
            val dialog = type.getDeclaredField("privateDialog").apply { isAccessible = true }
            if (renderFirst) {
                main.idle()
                assertEquals(2, list.adapter?.itemCount)
                screen.onDeleteRequested(item)
                assertNotNull(dialog.get(activity))
            }
            var inserts = 0
            list.adapter?.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                override fun onItemRangeInserted(positionStart: Int, itemCount: Int) { inserts += itemCount }
            })
            revoke(vault, item.id)
            main.idle()
            assertEquals(0, inserts)
            assertEquals(0, list.adapter?.itemCount)
            assertNull(dialog.get(activity))
            assertTrue((type.getDeclaredField("metadata").apply { isAccessible = true }.get(activity) as List<*>).isEmpty())
        } finally {
            page.pause().stop().destroy()
            slot.set(graph, previous)
        }
    }
}
