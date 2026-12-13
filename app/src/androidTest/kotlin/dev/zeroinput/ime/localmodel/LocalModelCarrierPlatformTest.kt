package dev.zeroinput.ime.localmodel

import android.app.Application
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Dedicated offline fixture only. Real model storage and callbacks, synthetic worker output. */
@RunWith(AndroidJUnit4::class)
class LocalModelCarrierPlatformTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val id = LocalModelCatalog.QWEN_06_ID

    @Test fun carrierPressureRemovalAndRestartRespectLeaseLifetime() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicCarrierLease") == "true")
        val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "public-carrier-").toFile()
        val isolated = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = root
        }
        try {
            LocalModels(isolated, isLowMemory = { false }).use { models ->
                val release = LocalModelCatalog.entries.single { it.release.id == id }.release
                val fixtures = app.noBackupFilesDir.resolve("local-model-cpu-probe")
                models.store.install(release, { fixtures.resolve(it.name).inputStream() },
                    { GgufMetadata.verify(it, "qwen3") }, { false }, {})
                verifyStop(models, remove = false)
                verifyStop(models, remove = true)
            }
            LocalModels(isolated).use { restarted ->
                assertNull(restarted.worker.activeModelId())
                assertNull(restarted.store.acquire(id) { false })
                assertNull(restarted.store.installed(id))
            }
        } finally { assertTrue(root.deleteRecursively()) }
    }

    @Suppress("DEPRECATION")
    private fun verifyStop(models: LocalModels, remove: Boolean) {
        val acquired = CompletableFuture<File>()
        val signal = CountDownLatch(1)
        val cleanup = CountDownLatch(1)
        val released = CompletableFuture<LocalModelExecutor.Task.Stop?>()
        val late = byteArrayOf(1)
        val worker = models.worker
        checkNotNull(worker.submitCarrier(id, 60_000, { task, result ->
            released.complete(if (result == null) task.stopReason else null)
        }) { task ->
            try {
                check(task.kind == LocalModelExecutor.Kind.CARRIER)
                checkNotNull(models.acquireForInference(id, task)).use { lease ->
                    models.watchRuntimeMemory(task).use {
                        task.registerCancellation { signal.countDown() }.use {
                            acquired.complete(lease.files.single())
                            check(cleanup.await(30, TimeUnit.SECONDS))
                            late
                        }
                    }
                }
            } catch (failure: Exception) {
                acquired.completeExceptionally(failure)
                released.completeExceptionally(failure)
                null
            }
        })
        val file = try {
            val weights = acquired.get(25, TimeUnit.SECONDS)
            models.cancelChat()
            assertEquals(1L, signal.count)
            if (remove) {
                val removed = CompletableFuture<Boolean>()
                models.remove(id) { removed.complete(it) }
                assertTrue(removed.get(10, TimeUnit.SECONDS))
                assertNull(models.store.installed(id))
            } else {
                instrumentation.runOnMainSync { (app.applicationContext as Application).onLowMemory() }
            }
            assertTrue(signal.await(2, TimeUnit.SECONDS))
            assertTrue(weights.isFile)
            assertEquals(id, worker.activeModelId())
            assertNull(worker.submitText(id, 1_000) {})
            assertFalse(released.isDone)
            weights
        } finally { cleanup.countDown() }
        val expected = if (remove) LocalModelExecutor.Task.Stop.CANCELLED else LocalModelExecutor.Task.Stop.LOW_MEMORY
        assertEquals(expected, released.get(10, TimeUnit.SECONDS))
        assertTrue(late.all { it == 0.toByte() })
        assertEquals(!remove, file.isFile)
        assertNull(worker.activeModelId())
    }
}
