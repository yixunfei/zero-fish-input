package dev.zeroinput.ime.expressions

import android.app.Activity
import android.content.Intent
import dev.zeroinput.ime.management.fixtureBackupDocument
import dev.zeroinput.ime.management.fixtureImportDocument
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.EncryptedExportCipher
import dev.zeroinput.userdata.PersonalExpressionRepository
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ExpressionExportLifecycleTest {
    @Test fun aCommittedImportStillNotifiesOtherViewsWhenTheManagerPausesBeforeDelivery() {
        val page = Robolectric.buildActivity(ExportFixtureActivity::class.java).setup()
        val activity = page.get()
        val updates = AtomicInteger()
        val graph = (activity.application as ZeroInputApplication).graph
        val observer = graph.observeExpressions { updates.incrementAndGet() }
        try {
            settle(activity)
            val request = startImport(activity)
            val uri = fixtureImportDocument(importBytes())
            assertTrue(activity.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(uri)))
            finishWorker(activity)
            assertEquals(2, activity.values().size)
            page.pause()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, updates.get())
            assertEquals(0, (field(activity, "adapter") as RecyclerView.Adapter<*>).itemCount)
            page.resume()
            settle(activity)
            assertEquals(2, (field(activity, "adapter") as RecyclerView.Adapter<*>).itemCount)
            assertEquals(1, updates.get())
        } finally {
            observer.close()
            page.pause().stop().destroy()
        }
    }

    @Test fun invalidImportDoesNotAnnounceAChangeAndFreshImportNotifiesOnlyOnce() {
        val page = Robolectric.buildActivity(ExportFixtureActivity::class.java).setup()
        val activity = page.get()
        val graph = (activity.application as ZeroInputApplication).graph
        val updates = AtomicInteger()
        val observer = graph.observeExpressions { updates.incrementAndGet() }
        try {
            settle(activity)
            fun deliver(bytes: ByteArray) {
                val request = startImport(activity)
                val uri = fixtureImportDocument(bytes)
                assertTrue(activity.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(uri)))
                settle(activity)
            }
            deliver(byteArrayOf(0))
            assertEquals(0, updates.get())
            assertEquals(1, activity.values().size)
            deliver(importBytes())
            assertEquals(1, updates.get())
            assertEquals(2, (field(activity, "adapter") as RecyclerView.Adapter<*>).itemCount)
            assertEquals(activity.getString(R.string.expression_imported),
                org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        } finally {
            observer.close()
            page.pause().stop().destroy()
        }
    }

    @Test fun aQueuedListCannotRedisplayExpressionsAfterDeletion() {
        val page = Robolectric.buildActivity(ExportFixtureActivity::class.java).setup()
        val activity = page.get()
        try {
            settle(activity)
            val adapter = field(activity, "adapter") as RecyclerView.Adapter<*>
            assertEquals(1, adapter.itemCount)
            page.pause()
            var inserts = 0
            adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                override fun onItemRangeInserted(positionStart: Int, itemCount: Int) { inserts += itemCount }
            })
            page.resume()
            finishWorker(activity)
            activity.clearFixture()
            settle(activity)
            assertEquals(0, inserts)
            assertEquals(0, adapter.itemCount)
            val status = field(activity, "status") as View
            assertEquals(activity.getString(R.string.expression_custom_empty),
                status.findViewById<TextView>(R.id.management_status_message).text.toString())
        } finally { page.pause().stop().destroy() }
    }

    @Test fun aClearedLibraryCannotAuthorizeAnExportFromAnOldDialog() {
        val page = Robolectric.buildActivity(ExportFixtureActivity::class.java).setup()
        val activity = page.get()
        try {
            settle(activity)
            val old = confirmExport(activity)
            activity.clearFixture()
            old.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            settle(activity)
            assertNull(shadowOf(activity).nextStartedActivityForResult)
            assertEquals(0, activity.encryptions)
            launchExport(activity)
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, shadowOf(activity).nextStartedActivityForResult.intent.action)
        } finally { page.pause().stop().destroy() }
    }

    @Test fun clearingWhileThePickerIsOpenOrBeforeResumePreventsOpeningTheSource() {
        for (beforeResult in listOf(true, false)) {
            val page = Robolectric.buildActivity(ExportFixtureActivity::class.java).setup()
            val activity = page.get()
            try {
                settle(activity)
                val request = startImport(activity)
                page.pause().stop()
                if (beforeResult) activity.clearFixture()
                page.restart().start()
                var opens = 0
                val uri = fixtureImportDocument(importBytes()) { opens++ }
                assertTrue(activity.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(uri)))
                if (!beforeResult) activity.clearFixture()
                page.resume()
                settle(activity)
                assertEquals(0, opens)
                assertEquals(0, activity.decryptions)
                assertTrue(activity.values().isEmpty())
            } finally { page.pause().stop().destroy() }
        }
    }

    @Test fun clearingDuringAReadCannotAuthorizeTheOldDocumentAgainstTheNewLibrary() {
        val page = Robolectric.buildActivity(ExportFixtureActivity::class.java).setup()
        val activity = page.get()
        try {
            settle(activity)
            val request = startImport(activity)
            var opens = 0
            val uri = fixtureImportDocument(importBytes()) {
                opens++
                activity.clearFixture()
            }
            assertTrue(activity.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(uri)))
            settle(activity)
            assertEquals(1, opens)
            assertEquals(0, activity.decryptions)
            assertTrue(activity.values().isEmpty())
        } finally { page.pause().stop().destroy() }
    }

    @Test fun cancelledPickerAndFreshImportBeforeOrAfterResumeOpenOnlyTheNewDocumentOnce() {
        for (beforeResume in listOf(true, false)) {
            val page = Robolectric.buildActivity(ExportFixtureActivity::class.java).setup()
            val activity = page.get()
            try {
                settle(activity)
                val cancel = startImport(activity)
                activity.activityResultRegistry.dispatchResult(cancel, Activity.RESULT_CANCELED, null)
                settle(activity)
                assertEquals(0, activity.decryptions)
                val request = startImport(activity)
                page.pause().stop().restart().start()
                if (!beforeResume) page.resume()
                var opens = 0
                val uri = fixtureImportDocument(importBytes()) { opens++ }
                assertTrue(activity.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(uri)))
                if (beforeResume) page.resume()
                settle(activity)
                assertEquals(1, opens)
                assertEquals(1, activity.decryptions)
                assertTrue(activity.values() == setOf("public fixture", "new fixture"))
            } finally { page.pause().stop().destroy() }
        }
    }

    private fun startImport(activity: ExportFixtureActivity): Int {
        val toolbar = field(activity, "toolbar") as com.google.android.material.appbar.MaterialToolbar
        val item = (0 until toolbar.menu.size()).map(toolbar.menu::getItem).single {
            it.title == activity.getString(R.string.expression_import)
        }
        assertTrue(toolbar.menu.performIdentifierAction(item.itemId, 0))
        shadowOf(Looper.getMainLooper()).idle()
        val request = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.intent.action)
        return request.requestCode
    }

    private fun importBytes() = ExportFixtureActivity.repository().apply {
        save(null, "new fixture", "new", "", "custom")
    }.exportEncrypted()

    @Test fun resultBeforeResumeAndResultDuringRefreshBothProduceImportableExports() {
        for (beforeResume in listOf(true, false)) {
            val controller = Robolectric.buildActivity(ExportFixtureActivity::class.java).create().start().resume().visible()
            val activity = controller.get()
            settle(activity)
            launchExport(activity)
            val launched = shadowOf(activity).nextStartedActivityForResult
            controller.pause().stop().restart().start()
            val output = java.io.File(activity.cacheDir, "public-export-$beforeResume.zexp").apply { writeBytes(byteArrayOf()) }
            if (!beforeResume) controller.resume()
            assertTrue(activity.activityResultRegistry.dispatchResult(launched.requestCode, Activity.RESULT_OK,
                Intent().setData(fixtureBackupDocument(output))))
            if (beforeResume) controller.resume()
            settle(activity)
            assertEquals(1, activity.encryptions)
            assertTrue(output.length() > 0)
            val destination = ExportFixtureActivity.repository()
            assertEquals(1, destination.importEncrypted(output.readBytes()))
            assertEquals("public fixture", destination.read().custom.single().value)
            controller.pause().stop().destroy()
        }
    }

    @Test fun cancelledPickerNeverCallsTheExporter() {
        val controller = Robolectric.buildActivity(ExportFixtureActivity::class.java).create().start().resume()
        val activity = controller.get()
        settle(activity)
        launchExport(activity)
        val launched = shadowOf(activity).nextStartedActivityForResult
        controller.pause().stop().restart().start()
        activity.activityResultRegistry.dispatchResult(launched.requestCode, Activity.RESULT_CANCELED, null)
        controller.resume()
        settle(activity)
        assertEquals(0, activity.encryptions)
        controller.pause().stop().destroy()
    }

    @Test fun dataDeletionWhileChoosingADestinationRevokesTheExport() {
        val controller = Robolectric.buildActivity(ExportFixtureActivity::class.java).create().start().resume()
        val activity = controller.get()
        settle(activity)
        launchExport(activity)
        val launched = shadowOf(activity).nextStartedActivityForResult
        controller.pause().stop()
        activity.clearFixture()
        controller.restart().start()
        val output = java.io.File(activity.cacheDir, "revoked-export.zexp").apply { writeBytes(byteArrayOf()) }
        activity.activityResultRegistry.dispatchResult(launched.requestCode, Activity.RESULT_OK, Intent().setData(fixtureBackupDocument(output)))
        controller.resume()
        settle(activity)
        assertEquals(0, activity.encryptions)
        assertEquals(0L, output.length())
        assertEquals(activity.getString(R.string.expression_export_failed), org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        controller.pause().stop().destroy()
    }

    @Test fun recreationRevokesTheDestinationAndReportsAnIncompleteExport() {
        val controller = Robolectric.buildActivity(ExportFixtureActivity::class.java).create().start().resume()
        val activity = controller.get()
        settle(activity)
        launchExport(activity)
        val state = Bundle()
        controller.pause().saveInstanceState(state).stop().destroy()
        val recreated = Robolectric.buildActivity(ExportFixtureActivity::class.java).create(state).start().resume()
        settle(recreated.get())
        assertEquals(0, recreated.get().encryptions)
        assertEquals(recreated.get().getString(R.string.expression_export_failed), org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        val status = field(recreated.get(), "status") as View
        val message = status.findViewById<TextView>(R.id.management_status_message)
        val warning = recreated.get().getString(R.string.expression_export_failed)
        assertTrue(message.text.contains(warning))
        val retry = status.findViewById<View>(R.id.management_status_retry)
        assertEquals(View.VISIBLE, retry.visibility)
        assertTrue(retry.performClick())
        settle(recreated.get())
        assertFalse(message.text.contains(warning))
        assertEquals(View.GONE, retry.visibility)
        assertEquals(0, recreated.get().encryptions)
        recreated.pause().stop().destroy()
    }

    @Test fun returningToTheLibraryWhileTheDestinationIsStillOpeningReloadsWithoutRetrying() {
        val page = Robolectric.buildActivity(ExportFixtureActivity::class.java).setup()
        val activity = page.get()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val opens = AtomicInteger()
        val output = java.io.File.createTempFile("public-export", ".zexp", activity.cacheDir)
        try {
            settle(activity)
            launchExport(activity)
            val request = shadowOf(activity).nextStartedActivityForResult
            val uri = fixtureBackupDocument(output) {
                opens.incrementAndGet()
                entered.countDown()
                while (release.count != 0L) {
                    try { check(release.await(10, TimeUnit.SECONDS)) } catch (_: InterruptedException) { }
                }
            }
            assertTrue(activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK,
                Intent().setData(uri)))
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            page.pause().stop().restart().start().resume()
            settle(activity)
            assertEquals(1, (field(activity, "adapter") as RecyclerView.Adapter<*>).itemCount)
            val status = field(activity, "status") as View
            assertTrue(status.findViewById<TextView>(R.id.management_status_message).text
                .contains(activity.getString(R.string.expression_export_failed)))
            assertEquals(1, activity.encryptions)
            assertEquals(1, opens.get())
            assertEquals(0L, output.length())
        } finally {
            release.countDown()
            page.pause().stop().destroy()
            output.delete()
        }
    }

    @Test fun failedDestinationWriteReportsFailureWithoutRetry() {
        val controller = Robolectric.buildActivity(ExportFixtureActivity::class.java).create().start().resume()
        val activity = controller.get()
        settle(activity)
        launchExport(activity)
        val launched = shadowOf(activity).nextStartedActivityForResult
        val output = java.io.File(activity.cacheDir, "missing-parent/fixture.zexp")
        activity.activityResultRegistry.dispatchResult(launched.requestCode, Activity.RESULT_OK, Intent().setData(fixtureBackupDocument(output)))
        settle(activity)
        assertEquals(1, activity.encryptions)
        assertFalse(output.exists())
        assertEquals(activity.getString(R.string.expression_export_failed), org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        controller.pause().stop().destroy()
    }

    private fun finishWorker(activity: ExportFixtureActivity) {
        (field(activity, "worker") as ExecutorService).submit {}.get(5, TimeUnit.SECONDS)
    }

    private fun settle(activity: ExportFixtureActivity) {
        repeat(4) {
            finishWorker(activity)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun confirmExport(activity: ExportFixtureActivity): androidx.appcompat.app.AlertDialog {
        ExpressionManagerActivity::class.java.getDeclaredMethod("confirmExport").apply { isAccessible = true }.invoke(activity)
        return field(activity, "confirmation") as androidx.appcompat.app.AlertDialog
    }

    private fun launchExport(activity: ExportFixtureActivity) {
        confirmExport(activity).getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun field(activity: ExportFixtureActivity, name: String): Any =
        requireNotNull(ExpressionManagerActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity))
}

class ExportFixtureActivity : ExpressionManagerActivity() {
    var encryptions = 0
    var decryptions = 0
    override val repository = repository(onDecrypt = { decryptions++ }, onEncrypt = { encryptions++ }).also {
        it.save(null, "public fixture", "fixture", "public", "custom")
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_ZeroInput)
        super.onCreate(savedInstanceState)
    }
    fun clearFixture() { repository.clear() }
    fun values() = repository.read().custom.map { it.value }.toSet()

    companion object {
        // A reversible fixture cipher lets the test verify the repository format round trip.
        fun repository(onDecrypt: () -> Unit = {}, onEncrypt: () -> Unit = {}): PersonalExpressionRepository {
            var stored: ByteArray? = null
            return PersonalExpressionRepository(object : EncryptedStore {
                override fun read() = stored?.copyOf()
                override fun write(plaintext: ByteArray) { stored = plaintext.copyOf() }
                override fun delete(deleteKey: Boolean) { stored = null }
            }, object : EncryptedExportCipher {
                override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                    onEncrypt()
                    return plaintext.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
                }
                override fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray {
                    onDecrypt()
                    return payload.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
                }
            })
        }
    }
}
