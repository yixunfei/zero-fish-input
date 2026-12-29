package dev.zeroinput.ime.localmodel

import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.core.view.descendants
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class LocalModelRemovalTest {
    @Test fun returningToSettingsShowsPendingRemovalThenFailureAndAllowsRetry() {
        val app = RuntimeEnvironment.getApplication() as ZeroInputApplication
        val models = app.graph.localModels
        val entry = LocalModelCatalog.entries.first()
        val id = entry.release.id
        // A nonempty directory at the active marker simulates a removal that cannot complete.
        val marker = app.noBackupFilesDir.resolve("local-models/$id/active")
        assertTrue(marker.mkdirs())
        val child = marker.resolve("fixture")
        assertTrue(child.createNewFile())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val check = checkNotNull(models.verifyInstalled {
            entered.countDown()
            release.await(30, TimeUnit.SECONDS)
        })
        val page = Robolectric.buildActivity(LocalModelSettingsActivity::class.java)
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val activity = page.setup().get()
            val root = activity.window.decorView as ViewGroup
            fun status(message: Int) = root.descendants.filterIsInstance<TextView>().any {
                it.text == activity.getString(message)
            }
            fun removeButton() = root.descendants.filterIsInstance<Button>().single {
                it.contentDescription == activity.getString(R.string.local_model_remove_named, entry.name)
            }
            val result = CompletableFuture<Boolean>()
            models.remove(id) { result.complete(it) }
            page.pause().stop().restart().start().resume()
            assertTrue(status(R.string.local_model_removing))
            assertFalse(removeButton().isEnabled)
            page.pause().stop()
            release.countDown()
            assertFalse(result.get(5, TimeUnit.SECONDS))
            page.restart().start().resume()
            assertTrue(status(R.string.local_model_remove_failed))
            assertTrue(removeButton().isEnabled)
            assertTrue(child.delete())
            val retry = CompletableFuture<Boolean>()
            models.remove(id) { retry.complete(it) }
            assertTrue(retry.get(5, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(status(R.string.local_model_remove_failed))
            assertFalse(status(R.string.local_model_removing))
        } finally {
            release.countDown()
            check.close()
            page.pause().stop().destroy()
            child.delete()
            marker.delete()
        }
    }
}
