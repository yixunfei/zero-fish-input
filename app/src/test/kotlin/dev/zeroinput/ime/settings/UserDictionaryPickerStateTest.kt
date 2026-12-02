package dev.zeroinput.ime.settings

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import androidx.activity.result.ActivityResultLauncher
import dev.zeroinput.ime.ZeroInputApplication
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
        val application = org.robolectric.RuntimeEnvironment.getApplication() as ZeroInputApplication
        val graph = application.graph
        val slot = graph.javaClass.getDeclaredField("userLexicon").apply { isAccessible = true }
        val old = slot.get(graph)
        val repository = dev.zeroinput.userdata.UserLexiconRepository(object : dev.zeroinput.security.EncryptedStore {
            override fun read(): ByteArray? = null
            override fun write(plaintext: ByteArray) = Unit
            override fun delete(deleteKey: Boolean) = Unit
        }, object : dev.zeroinput.userdata.EncryptedExportCipher {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray) = byteArrayOf(42)
            override fun decrypt(payload: ByteArray, associatedData: ByteArray) = error("Unexpected import")
        })
        slot.set(graph, repository)
        val page = Robolectric.buildActivity(UserDictionaryActivity::class.java).setup()
        val activity = page.get()
        val file = java.io.File.createTempFile("public-dictionary", ".bin", activity.cacheDir)
        try {
            val type = UserDictionaryActivity::class.java
            val worker = type.getDeclaredField("worker").apply { isAccessible = true }.get(activity) as java.util.concurrent.ExecutorService
            val rows = descendants(activity.window.decorView).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().single()
            val exporter = type.getDeclaredField("exporter").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            (exporter.get(activity) as ActivityResultLauncher<String>).launch("public.zlex")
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
            } finally { release.countDown() }
            repeat(4) { worker.submit {}.get(); shadowOf(android.os.Looper.getMainLooper()).idle() }
            assertArrayEquals(byteArrayOf(42), file.readBytes())
            val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3)
            while (rows.adapter?.itemCount == 0 && System.nanoTime() < deadline) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.yield()
            }
            assertEquals(1, rows.adapter?.itemCount)
        } finally {
            page.pause().stop().destroy()
            slot.set(graph, old)
            file.delete()
        }
    }

    private fun searchField(root: View): EditText = checkNotNull(descendants(root).filterIsInstance<EditText>().singleOrNull())

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
