package dev.zeroinput.ime.localmodel

import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.core.view.descendants
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import java.io.IOException
import java.nio.file.Files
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
    @Test fun discardedProgressCannotResumeWhileTheStorageWorkerReportsAndRetriesCleanup() {
        val app = RuntimeEnvironment.getApplication()
        val release = LocalModelCatalog.speech.first().release
        val id = release.id
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        var blocked = true
        LocalModels(app, createStore = { root, releases, changed ->
            LocalModelStore(root, releases, cleanupChanged = changed, deletePath = { path ->
                if (blocked) {
                    entered.countDown()
                    unblock.await(5, TimeUnit.SECONDS)
                    throw IOException()
                }
                Files.deleteIfExists(path)
            }, availableBytes = { Long.MAX_VALUE })
        }).use { models ->
            val retry = LocalModelStore.Retry(release)
            assertThrows(ModelSourceUnavailable::class.java) {
                models.store.download(retry, LocalModelTransfer(), { _, _ -> ByteArray(8).inputStream() }, {},
                    { throw ModelSourceUnavailable() })
            }
            assertEquals(8L, retry.bytes)
            val failed = CountDownLatch(1)
            val cleaned = CountDownLatch(1)
            models.observe {
                if (!models.stagingCleanupRunning(id)) {
                    when (models.status(id)?.stagingCleanupFailed) {
                        true -> failed.countDown()
                        false -> cleaned.countDown()
                        null -> Unit
                    }
                }
            }.use {
                try {
                    models.discard(listOf(retry))
                    assertTrue(entered.await(5, TimeUnit.SECONDS))
                    assertTrue(models.stagingCleanupRunning(id))
                    assertTrue(retry.revoked)
                    assertEquals(0L, retry.bytes)
                } finally { unblock.countDown() }
                assertTrue(failed.await(5, TimeUnit.SECONDS))
                blocked = false
                models.retryStagingCleanup(id)
                assertTrue(cleaned.await(5, TimeUnit.SECONDS))
                assertEquals(LocalModelStore.Status(null, false), models.status(id))
                assertTrue(app.noBackupFilesDir.resolve("local-models/$id").listFiles().orEmpty().isEmpty())
            }
        }
    }

    @Test fun settingsOffersSeparateCleanupAfterAnUnreadableStagingDirectoryEvenWithoutAnInstalledModel() {
        val app = RuntimeEnvironment.getApplication() as ZeroInputApplication
        val entry = LocalModelCatalog.speech.first()
        val models = app.graph.localModels
        val parent = app.noBackupFilesDir.resolve("local-models")
        parent.mkdirs()
        val blocked = parent.resolve(entry.release.id)
        assertTrue(blocked.createNewFile())
        val page = Robolectric.buildActivity(LocalModelSettingsActivity::class.java, LocalModelSettingsActivity.voiceInput(app))
        fun awaitRefresh() {
            val completed = CountDownLatch(1)
            checkNotNull(models.verifyInstalled(emptyList()) { completed.countDown() }).use {
                assertTrue(completed.await(5, TimeUnit.SECONDS))
            }
            shadowOf(Looper.getMainLooper()).idle()
        }
        try {
            val activity = page.setup().get()
            val root = activity.window.decorView as ViewGroup
            fun retry() = root.descendants.filterIsInstance<Button>().singleOrNull {
                it.contentDescription == activity.getString(R.string.local_model_staging_retry_named, entry.name)
            }
            awaitRefresh()
            assertTrue(root.descendants.filterIsInstance<TextView>().any {
                it.text == activity.getString(R.string.local_model_staging_failed)
            })
            val before = checkNotNull(models.status(entry.release.id))
            assertTrue(before.stagingCleanupFailed)
            assertTrue(blocked.delete())
            assertTrue(checkNotNull(retry()).performClick())
            awaitRefresh()
            assertNull(retry())
            assertEquals(before.copy(stagingCleanupFailed = false), models.status(entry.release.id))
        } finally {
            page.pause().stop().destroy()
            blocked.delete()
        }
    }

    @Test fun failedDeletionAfterRemovingThePointerIsReportedAndRetriedOnTheStorageWorker() {
        val app = RuntimeEnvironment.getApplication()
        val id = LocalModelCatalog.DICTATION_ID
        var blocked = true
        LocalModels(app, createStore = { root, releases, changed ->
            LocalModelStore(root, releases, cleanupChanged = changed, deletePath = { path ->
                if (blocked && path.fileName.toString() == "tokens.txt") throw IOException()
                Files.deleteIfExists(path)
            })
        }).use { models ->
            val dir = app.noBackupFilesDir.resolve("local-models/$id")
            val version = dir.resolve("version-aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
            assertTrue(version.mkdirs())
            val file = version.resolve("tokens.txt")
            assertTrue(file.createNewFile())
            val marker = dir.resolve("active")
            assertTrue(marker.createNewFile())
            try {
                val removed = CompletableFuture<Boolean>()
                models.remove(id) { removed.complete(it) }
                assertFalse(removed.get(5, TimeUnit.SECONDS))
                assertFalse(marker.exists())
                assertTrue(file.exists())
                assertFalse(models.isInstalled(id))
                assertEquals(LocalModelStore.Cleanup.FAILED, models.status(id)?.cleanup)
                blocked = false
                val retry = CompletableFuture<Boolean>()
                models.remove(id) { retry.complete(it) }
                assertTrue(retry.get(5, TimeUnit.SECONDS))
                assertFalse(version.exists())
                assertEquals(LocalModelStore.Status(null, false), models.status(id))
                assertNull(models.removalStates[id])
            } finally {
                file.delete()
                version.delete()
                marker.delete()
            }
        }
    }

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
        val page = Robolectric.buildActivity(LocalModelSettingsActivity::class.java, LocalModelSettingsActivity.voiceInput(app))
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
