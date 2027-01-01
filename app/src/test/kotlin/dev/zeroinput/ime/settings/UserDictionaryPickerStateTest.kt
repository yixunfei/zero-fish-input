package dev.zeroinput.ime.settings

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.activity.result.ActivityResultLauncher
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.management.UncertainBackupWrite
import dev.zeroinput.ime.management.fixtureImportDocument
import dev.zeroinput.userdata.UserLexiconRepository
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class UserDictionaryPickerStateTest {
    @Test fun recreatedImportBeforeCommitWarnsWithoutReopeningTheSource() = interruptedImport(committed = false)

    @Test fun recreatedImportAfterCommitWarnsAndReloadsTheImportedRowOnce() = interruptedImport(committed = true)

    private fun interruptedImport(committed: Boolean) = withLexicon(decrypt = { it.copyOf() }) { repository ->
        val existing = repository.addPhrase("fixture", "public fixture", dev.zeroinput.engine.api.InputLanguage.ENGLISH)
        val payload = repository.exportJson()
        repository.remove(existing)
        val writes = AtomicInteger()
        repository.onManagementChange = { writes.incrementAndGet() }
        val first = Robolectric.buildActivity(UserDictionaryActivity::class.java).setup()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val opens = AtomicInteger()
        val state = Bundle()
        try {
            startImport(first.get(), payload) {
                opens.incrementAndGet()
                entered.countDown()
                if (!committed) check(release.await(10, TimeUnit.SECONDS))
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            if (committed) finishWorker(first.get())
            first.pause().saveInstanceState(state).stop().destroy()
        } finally { release.countDown(); payload.fill(0) }
        val page = Robolectric.buildActivity(UserDictionaryActivity::class.java).setup(state)
        try {
            val activity = page.get()
            settle(activity)
            val status = activity.findViewById<android.widget.TextView>(R.id.management_status_message)
            val warning = activity.getString(R.string.user_dictionary_import_uncertain)
            assertTrue(status.text.contains(warning))
            assertTrue(activity.findViewById<View>(R.id.management_status_retry).performClick())
            settle(activity)
            assertFalse(status.text.contains(warning))
            assertEquals(1, opens.get())
            assertEquals(if (committed) 1 else 0, writes.get())
            assertEquals(writes.get(), repository.list().size)
        } finally { page.pause().stop().destroy() }
    }

    @Test fun delayedSearchUsesOnlyLatestPrefixAfterSuccessfulOrFailedImport() {
        for (success in listOf(true, false)) {
            val queries = mutableListOf<String>()
            withLexicon(decrypt = { it.copyOf() }, readingMatches = { _, prefix ->
                queries += prefix
                false
            }) { repository ->
                repository.addPhrase("seed", "词", dev.zeroinput.engine.api.InputLanguage.CHINESE)
                val page = Robolectric.buildActivity(UserDictionaryActivity::class.java).setup()
                val activity = page.get()
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                try {
                    val payload = if (success) """{"format":1,"terms":[]}""".toByteArray() else byteArrayOf(0)
                    startImport(activity, payload) {
                        entered.countDown()
                        check(release.await(10, TimeUnit.SECONDS))
                    }
                    assertTrue(entered.await(5, TimeUnit.SECONDS))
                    val search = searchField(activity.window.decorView)
                    for (prefix in listOf("old", "final")) {
                        search.setText(prefix)
                        shadowOf(android.os.Looper.getMainLooper()).idleFor(300, TimeUnit.MILLISECONDS)
                    }
                    release.countDown()
                    settle(activity)
                    assertEquals(listOf("final"), queries)
                    val message = activity.findViewById<android.widget.TextView>(R.id.management_status_message).text
                    assertTrue(message.contains(activity.getString(R.string.user_dictionary_no_matches)))
                    assertEquals(!success, message.contains(activity.getString(R.string.user_dictionary_invalid)))
                } finally { release.countDown(); page.pause().stop().destroy() }
            }
        }
    }

    private fun finishWorker(activity: UserDictionaryActivity) {
        val worker = UserDictionaryActivity::class.java.getDeclaredField("worker").apply { isAccessible = true }
            .get(activity) as ExecutorService
        worker.submit {}.get(5, TimeUnit.SECONDS)
    }

    private fun settle(activity: UserDictionaryActivity) = repeat(3) {
        finishWorker(activity)
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun startImport(activity: UserDictionaryActivity, payload: ByteArray, onOpen: () -> Unit) {
        settle(activity)
        val type = UserDictionaryActivity::class.java
        type.getDeclaredMethod("confirmImport").apply { isAccessible = true }.invoke(activity)
        val dialog = type.getDeclaredField("phraseDialog").apply { isAccessible = true }
            .get(activity) as androidx.appcompat.app.AlertDialog
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val request = shadowOf(activity).nextStartedActivityForResult
        val document = fixtureImportDocument(payload, onOpen)
        assertTrue(activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, Intent().setData(document)))
    }

    @Test fun importApprovedBeforeDeletionExpiresWhenThePickerReturns() = withLexicon { repository ->
        val page = Robolectric.buildActivity(UserDictionaryActivity::class.java).setup()
        val activity = page.get()
        try {
            UserDictionaryActivity::class.java.getDeclaredMethod("confirmImport").apply { isAccessible = true }.invoke(activity)
            val dialog = UserDictionaryActivity::class.java.getDeclaredField("phraseDialog").apply { isAccessible = true }
                .get(activity) as androidx.appcompat.app.AlertDialog
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val request = shadowOf(activity).nextStartedActivityForResult
            repository.clear()
            activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK,
                Intent().setData(android.net.Uri.parse("content://fixture/stale")))
            assertEquals(activity.getString(dev.zeroinput.ime.R.string.user_dictionary_import_expired),
                org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        } finally { page.pause().stop().destroy() }
    }

    @Test fun recreationRetainsThePendingPickerRequestButClearsThePrivateQuery() {
        val first = Robolectric.buildActivity(UserDictionaryActivity::class.java).setup()
        val activity = first.get()
        val search = searchField(activity.window.decorView)
        search.id = View.generateViewId()
        search.setText("private fixture")
        assertFalse(search.isSaveEnabled)
        val field = UserDictionaryActivity::class.java.getDeclaredField("importer").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (field.get(activity) as ActivityResultLauncher<Array<String>>).launch(arrayOf("application/octet-stream"))
        val request = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.intent.action)
        val state = Bundle()
        first.pause().saveInstanceState(state).stop().destroy()
        val recreated = Robolectric.buildActivity(UserDictionaryActivity::class.java).setup(state)
        try {
            val restored = recreated.get()
            assertTrue(restored.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_CANCELED, null))
            assertTrue(searchField(restored.window.decorView).text.isEmpty())
        } finally { recreated.pause().stop().destroy() }
    }

    @Test fun exportSupersedingAnUnfinishedListReadRefreshesTheRows() {
        verifyExportDuringListRead(ExportResult.SUCCESS)
    }

    @Test fun uncertainWriteAllowsReloadingTheListWithoutRepeatingTheExport() {
        verifyExportDuringListRead(ExportResult.UNCERTAIN)
    }

    @Test fun stoppedExportWarningSurvivesAutomaticListRefresh() {
        verifyExportDuringListRead(ExportResult.STOPPED)
    }

    @Test fun clearDuringAnExportKeepsTheWarningAndNeverReplaysTheWrite() {
        verifyExportDuringListRead(ExportResult.CLEARED)
    }

    private enum class ExportResult { SUCCESS, UNCERTAIN, STOPPED, CLEARED }

    private fun withLexicon(
        encrypt: () -> ByteArray = { error("Unexpected export") },
        decrypt: (ByteArray) -> ByteArray = { error("Unexpected import") },
        failDelete: Boolean = false,
        readingMatches: (String, String) -> Boolean = { _, _ -> false },
        test: (UserLexiconRepository) -> Unit,
    ) {
        val application = org.robolectric.RuntimeEnvironment.getApplication() as ZeroInputApplication
        val graph = application.graph
        val slot = graph.javaClass.getDeclaredField("userLexicon").apply { isAccessible = true }
        val old = slot.get(graph)
        val repository = UserLexiconRepository(object : dev.zeroinput.security.EncryptedStore {
            private var stored: ByteArray? = null
            override fun read(): ByteArray? = stored?.copyOf()
            override fun write(plaintext: ByteArray) { stored = plaintext.copyOf() }
            override fun delete(deleteKey: Boolean) {
                if (failDelete) throw java.io.IOException()
                stored?.fill(0)
                stored = null
            }
        }, object : dev.zeroinput.userdata.EncryptedExportCipher {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray) = encrypt()
            override fun decrypt(payload: ByteArray, associatedData: ByteArray) = decrypt(payload)
        }, readingMatches)
        slot.set(graph, repository)
        try { test(repository) } finally { slot.set(graph, old) }
    }

    @Test fun delayedSearchStillRunsAfterAnOlderQueryFails() {
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        withLexicon(readingMatches = { _, query ->
            if (query == "old") {
                started.countDown()
                release.await(10, java.util.concurrent.TimeUnit.SECONDS)
                error("Fixture read failed")
            }
            false
        }) { repository ->
            repository.addPhrase("new", "新", dev.zeroinput.engine.api.InputLanguage.CHINESE)
            val page = Robolectric.buildActivity(UserDictionaryActivity::class.java).setup()
            try {
                val activity = page.get()
                val worker = UserDictionaryActivity::class.java.getDeclaredField("worker").apply { isAccessible = true }
                    .get(activity) as java.util.concurrent.ExecutorService
                val main = shadowOf(android.os.Looper.getMainLooper())
                fun settle() { worker.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS); main.idle() }
                settle()
                val search = searchField(activity.window.decorView)
                search.setText("old")
                search.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)
                assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
                search.setText("new")
                main.idleFor(300, java.util.concurrent.TimeUnit.MILLISECONDS)
                release.countDown()
                repeat(2) { settle() }
                val status = activity.findViewById<android.widget.TextView>(R.id.management_status_message)
                assertEquals(activity.getString(R.string.user_dictionary_page_range, 1, 1), status.text.toString())
            } finally { release.countDown(); page.pause().stop().destroy() }
        }
    }

    @Test fun failedExportLaunchReleasesTheRequestBeforeRetry() {
        val page = Robolectric.buildActivity(UserDictionaryActivity::class.java).setup()
        val activity = page.get()
        try {
            val type = UserDictionaryActivity::class.java
            val field = type.getDeclaredField("exporter").apply { isAccessible = true }
            val real = field.get(activity)
            val launch = type.getDeclaredMethod("launchExport").apply { isAccessible = true }
            val transfer = androidx.lifecycle.ViewModelProvider(activity)[UserDictionaryActivity.TransferState::class.java]
            for (failure in listOf(android.content.ActivityNotFoundException(), SecurityException())) {
                field.set(activity, object : ActivityResultLauncher<String>() {
                    override fun getContract() = androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")
                    override fun launch(input: String, options: androidx.core.app.ActivityOptionsCompat?) = throw failure
                    override fun unregister() = Unit
                })
                launch.invoke(activity)
                assertNull(transfer.exportGeneration)
                assertFalse(transfer.writing)
                assertNull(shadowOf(activity).nextStartedActivityForResult)
            }
            field.set(activity, real)
            launch.invoke(activity)
            val request = shadowOf(activity).nextStartedActivityForResult
            assertNotNull(transfer.exportGeneration)
            activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_CANCELED, null)
            assertNull(transfer.exportGeneration)
            assertFalse(transfer.writing)
        } finally { page.pause().stop().destroy() }
    }

    @Test fun aCompletedSearchCannotPublishItsRowsAfterClear() = checkSearchAfterClear(failDelete = false)

    @Test fun failedDeletionHidesQueuedRowsAndOffersReloadInsteadOfAnEmptyList() =
        checkSearchAfterClear(failDelete = true)

    private fun checkSearchAfterClear(failDelete: Boolean) = withLexicon(failDelete = failDelete) { repository ->
        repository.addPhrase("public", "public fixture", dev.zeroinput.engine.api.InputLanguage.ENGLISH)
        val page = Robolectric.buildActivity(UserDictionaryActivity::class.java).setup()
        try {
            val activity = page.get()
            val root = activity.window.decorView
            val worker = UserDictionaryActivity::class.java.getDeclaredField("worker").apply { isAccessible = true }
                .get(activity) as java.util.concurrent.ExecutorService
            fun finishWork() = worker.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
            val main = shadowOf(android.os.Looper.getMainLooper())
            finishWork()
            main.idle()
            val rows = checkNotNull(descendants(root).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().single().adapter)
            assertEquals(1, rows.itemCount)
            val search = searchField(root)
            search.setText("public")
            search.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)
            var inserts = 0
            rows.registerAdapterDataObserver(object : androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
                override fun onItemRangeInserted(positionStart: Int, itemCount: Int) { inserts += itemCount }
            })
            finishWork()
            // The old page is queued on the main looper, ahead of any clear notification.
            if (failDelete) assertThrows(java.io.IOException::class.java) { repository.clear() }
            else repository.clear()
            main.idle()
            finishWork()
            main.idle()
            assertEquals(0, inserts)
            assertTrue(search.text.isEmpty())
            assertEquals(0, rows.itemCount)
            val message = if (failDelete) R.string.management_load_failed else R.string.user_dictionary_empty
            assertEquals(activity.getString(message),
                activity.findViewById<android.widget.TextView>(R.id.management_status_message).text.toString())
            assertEquals(failDelete, activity.findViewById<View>(R.id.management_status_retry).visibility == View.VISIBLE)
        } finally { page.pause().stop().destroy() }
    }

    @Test fun clearedDictionaryCannotAuthorizeAPickerFromAnOldConfirmation() = withLexicon { repository ->
        for (method in listOf("confirmImport", "confirmExport")) {
            val page = Robolectric.buildActivity(UserDictionaryActivity::class.java).setup()
            try {
                val activity = page.get()
                val type = UserDictionaryActivity::class.java
                type.getDeclaredMethod(method).apply { isAccessible = true }.invoke(activity)
                val dialog = type.getDeclaredField("phraseDialog").apply { isAccessible = true }
                    .get(activity) as androidx.appcompat.app.AlertDialog
                repository.clear()
                dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
                shadowOf(android.os.Looper.getMainLooper()).idle()
                assertNull(shadowOf(activity).nextStartedActivityForResult)
            } finally { page.pause().stop().destroy() }
        }
    }

    private fun verifyExportDuringListRead(result: ExportResult) {
        var encryptions = 0
        withLexicon(encrypt = {
            encryptions++
            if (result == ExportResult.UNCERTAIN) throw UncertainBackupWrite()
            byteArrayOf(42)
        }) { repository ->
            checkExportDuringListRead(result, repository) { encryptions }
        }
    }

    private fun checkExportDuringListRead(result: ExportResult, repository: UserLexiconRepository, encryptions: () -> Int) {
        val page = Robolectric.buildActivity(UserDictionaryActivity::class.java).setup()
        val activity = page.get()
        val file = java.io.File.createTempFile("public-dictionary", ".bin", activity.cacheDir)
        try {
            val type = UserDictionaryActivity::class.java
            val worker = type.getDeclaredField("worker").apply { isAccessible = true }.get(activity) as java.util.concurrent.ExecutorService
            val rows = descendants(activity.window.decorView).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().single()
            type.getDeclaredMethod("launchExport").apply { isAccessible = true }.invoke(activity)
            val request = shadowOf(activity).nextStartedActivityForResult
            page.pause().stop()
            repository.addPhrase("public", "public fixture", dev.zeroinput.engine.api.InputLanguage.ENGLISH)
            val release = java.util.concurrent.CountDownLatch(1)
            worker.submit { release.await(10, java.util.concurrent.TimeUnit.SECONDS) }
            try {
                page.restart().start().resume()
                assertEquals(0, rows.adapter?.itemCount)
                activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK,
                    Intent().setData(dev.zeroinput.ime.management.fixtureBackupDocument(file)))
                if (result == ExportResult.STOPPED) page.pause().stop().restart().start().resume()
                if (result == ExportResult.CLEARED) repository.clear()
            } finally { release.countDown() }
            fun settle() = repeat(4) { worker.submit {}.get(); shadowOf(android.os.Looper.getMainLooper()).idle() }
            settle()
            val retry = activity.findViewById<View>(R.id.management_status_retry)
            if (result != ExportResult.SUCCESS) {
                val status = activity.findViewById<android.widget.TextView>(R.id.management_status_message)
                assertTrue(status.text.contains(activity.getString(R.string.user_dictionary_export_uncertain)))
                assertEquals(View.VISIBLE, retry.visibility)
                assertTrue(retry.performClick())
                settle()
                assertFalse(status.text.contains(activity.getString(R.string.user_dictionary_export_uncertain)))
            }
            assertEquals(View.GONE, retry.visibility)
            val interrupted = result == ExportResult.STOPPED || result == ExportResult.CLEARED
            assertEquals(if (interrupted) 0 else 1, encryptions())
            assertArrayEquals(if (result == ExportResult.SUCCESS) byteArrayOf(42) else byteArrayOf(), file.readBytes())
            if (result == ExportResult.CLEARED) {
                assertEquals(0, rows.adapter?.itemCount)
                return
            }
            val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3)
            while (rows.adapter?.itemCount == 0 && System.nanoTime() < deadline) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.yield()
            }
            assertEquals(1, rows.adapter?.itemCount)
        } finally {
            page.pause().stop().destroy()
            file.delete()
        }
    }

    @Test fun exportApprovalFromBeforeDeletionCannotWriteToNewDocument() = withLexicon { repository ->
        val page = Robolectric.buildActivity(UserDictionaryActivity::class.java).setup()
        val activity = page.get()
        val target = java.io.File.createTempFile("public-picker", ".bin", activity.cacheDir)
        try {
            val type = UserDictionaryActivity::class.java
            type.getDeclaredMethod("launchExport").apply { isAccessible = true }.invoke(activity)
            val request = shadowOf(activity).nextStartedActivityForResult
            repository.clear()
            activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK,
                Intent().setData(dev.zeroinput.ime.management.fixtureBackupDocument(target)))
            assertEquals(activity.getString(dev.zeroinput.ime.R.string.user_dictionary_export_expired),
                org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
            assertEquals(0L, target.length())
        } finally { page.pause().stop().destroy(); target.delete() }
    }

    private fun searchField(root: View): EditText = checkNotNull(descendants(root).filterIsInstance<EditText>().singleOrNull())

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
