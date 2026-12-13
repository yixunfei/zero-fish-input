package dev.zeroinput.ime.localmodel

import android.content.ContextWrapper
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ai.api.AiAction
import dev.zeroinput.ai.api.AiProviderError
import dev.zeroinput.ai.api.AiStreamEvent
import dev.zeroinput.ai.api.LocalTextRequest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Opt-in repeated inference with two public weights in an isolated store. */
@RunWith(AndroidJUnit4::class)
class LocalModelLifecyclePlatformTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    @Test fun deletionBlocksNewReadersBeforeStorageCanRun() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicLocalLifecycleProbe") == "true")
        val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "local-removal-").toFile()
        val isolated = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = root
        }
        try {
            LocalModels(isolated).use { models ->
                val installed = install(models)
                val id = LocalModelCatalog.QWEN_06_ID
                val other = LocalModelCatalog.QWEN_17_ID
                val blocked = CountDownLatch(1)
                val resume = CountDownLatch(1)
                val result = CompletableFuture<Boolean>()
                val pinned = checkNotNull(models.store.acquire(id) { false })
                pinned.use {
                    checkNotNull(models.verifyInstalled {
                        blocked.countDown()
                        resume.await(60, TimeUnit.SECONDS)
                    })
                    try {
                        assertTrue(blocked.await(60, TimeUnit.SECONDS))
                        models.remove(id) { result.complete(it) }
                        assertFalse(result.isDone)
                        assertFalse("Pending deletion still permits inference", models.isInstalled(id))
                        assertTrue(models.installedChatModels().single().release.id == other)
                        val request = LocalTextRequest(id, AiAction.ASK, "What is the capital of France?")
                        try {
                            models.generate(request) {}.cancel()
                            throw AssertionError("Accepted a new request during deletion")
                        } catch (_: AiProviderError.Configuration) { /* No model available. */ }
                        val stale = LocalModelExecutor.Task(id)
                        models.acquireForInference(id, stale)?.use { throw AssertionError("Late lease") }
                        val duplicate = CompletableFuture<Boolean>()
                        models.remove(id) { duplicate.complete(it) }
                        assertFalse(duplicate.get(2, TimeUnit.SECONDS))
                        // Saturate the storage queue. A rejected removal must restore the other model.
                        repeat(4) { models.refresh() }
                        val rejected = CompletableFuture<Boolean>()
                        models.remove(other) { rejected.complete(it) }
                        assertFalse(rejected.get(2, TimeUnit.SECONDS))
                        assertTrue(models.isInstalled(other))
                        assertFalse(models.isInstalled(id))
                    } finally {
                        resume.countDown()
                    }
                    assertTrue(result.get(20, TimeUnit.SECONDS))
                    assertFalse(models.isInstalled(id))
                    assertTrue(pinned.files.single().exists())
                }
                assertFalse(installed.getValue(id).exists())
                answer(models, other, null, installed)
                assertReadersClosed(installed.values)
            }
        } finally { assertTrue(root.deleteRecursively()) }
    }

    @Test fun terminalCallbacksCanSwitchModelsAndRetryAfterLowMemory() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicLocalLifecycleProbe") == "true")
        val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "local-retry-").toFile()
        val isolated = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = root
        }
        val pressure = AtomicBoolean()
        try {
            LocalModels(isolated, isLowMemory = { pressure.getAndSet(false) }).use { models ->
                val installed = install(models)
                val ids = installed.keys.toList()
                val completed = CompletableFuture<Unit>()
                fun request(index: Int) {
                    val input = LocalTextRequest(ids[index % 2], AiAction.ASK, "What is the capital of France?")
                    models.generate(input) { event ->
                        if (event == AiStreamEvent.LocalGenerating) return@generate
                        try {
                            if (index == 2) {
                                assertTrue((event as? AiStreamEvent.Failed)?.error is AiProviderError.LowMemory)
                            } else {
                                assertTrue((event as? AiStreamEvent.Completed)?.text?.contains("Paris", ignoreCase = true) == true)
                            }
                            assertReadersClosed(installed.values)
                            if (index == 1) pressure.set(true)
                            if (index == 3) completed.complete(Unit) else request(index + 1)
                        } catch (error: AiProviderError.Policy) {
                            completed.completeExceptionally(AssertionError("Model still busy after terminal event $index"))
                        } catch (error: AssertionError) {
                            completed.completeExceptionally(error)
                        }
                    }
                }
                request(0)
                completed.get(240, TimeUnit.SECONDS)
            }
        } finally { assertTrue(root.deleteRecursively()) }
    }

    @Test fun switchingModelsClosesNativeReadersAndDropsCancelledAnswers() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicLocalLifecycleProbe") == "true")
        val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "local-lifecycle-").toFile()
        val isolated = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = root
        }
        try {
            LocalModels(isolated).use { models ->
                val installed = install(models)
                val ids = installed.keys.toList()
                repeat(20) { index ->
                    val id = ids[index % ids.size]
                    val start = SystemClock.elapsedRealtime()
                    // Twice switch immediately after cancelling a mapped reader, in both directions.
                    val previous = if (index in 10..11) ids.single { it != id } else null
                    answer(models, id, previous, installed)
                    assertReadersClosed(installed.values)
                    instrumentation.sendStatus(2, Bundle().apply {
                        putInt("iteration", index + 1)
                        putLong("elapsed_ms", SystemClock.elapsedRealtime() - start)
                        putLong("native_allocated_bytes", Debug.getNativeHeapAllocatedSize())
                        putLong("pss_kib", Debug.getPss())
                    })
                }
                for ((id, file) in installed) {
                    models.store.remove(id)
                    assertFalse("Reader retained its lease", file.exists())
                }
            }
        } finally {
            assertTrue(root.deleteRecursively())
        }
    }

    private fun install(models: LocalModels): Map<String, File> {
        val fixtures = app.noBackupFilesDir.resolve("local-model-cpu-probe")
        val files = listOf("qwen3-0-6b", "qwen3-1-7b").associateWith { id ->
            val release = LocalModelCatalog.entries.single { it.release.id == id }.release
            models.store.install(release, { fixtures.resolve(it.name).inputStream() },
                { GgufMetadata.verify(it, "qwen3") }, { false }, {})
            checkNotNull(models.store.acquire(id) { false }).use { it.files.single() }
        }
        val ready = CountDownLatch(1)
        models.observe { if (files.keys.all(models::isInstalled)) ready.countDown() }.use {
            models.refresh()
            assertTrue(ready.await(10, TimeUnit.SECONDS))
        }
        return files
    }

    private fun answer(models: LocalModels, id: String, previous: String?, installed: Map<String, File>) {
        val cancelled = mutableListOf<AiStreamEvent>()
        if (previous != null) {
            val handle = models.generate(LocalTextRequest(previous, AiAction.ASK, "Describe the history of Paris.")) {
                if (it != AiStreamEvent.LocalGenerating) cancelled.add(it)
            }
            awaitMappedModel(installed.getValue(previous))
            handle.cancel()
        }
        val idle = CountDownLatch(1)
        val answers = mutableListOf<AiStreamEvent>()
        models.worker.observeUsage {
            if (answers.isNotEmpty() && models.worker.activeModelId() == null) idle.countDown()
        }.use {
            models.generate(LocalTextRequest(id, AiAction.ASK, "What is the capital of France?")) { answers.add(it) }
            assertTrue(idle.await(125, TimeUnit.SECONDS))
        }
        if (previous != null) assertTrue(cancelled.single() === AiStreamEvent.Cancelled)
        assertTrue(answers.size == 2 && answers.first() === AiStreamEvent.LocalGenerating)
        val answer = answers.last() as? AiStreamEvent.Completed
        assertTrue(answer?.text?.contains("Paris", ignoreCase = true) == true)
    }

    private fun assertReadersClosed(files: Collection<File>) {
        val suffixes = files.map { "/${checkNotNull(it.parentFile).name}/${it.name}" }
        fun retained(path: String) = suffixes.any { path.removeSuffix(" (deleted)").endsWith(it) }
        assertTrue("Lingering model mapping", File("/proc/self/maps").useLines { it.none(::retained) })
        for (descriptor in checkNotNull(File("/proc/self/fd").listFiles())) {
            val path = try {
                Os.readlink(descriptor.path)
            } catch (error: ErrnoException) {
                if (error.errno != android.system.OsConstants.ENOENT) throw error
                continue // A descriptor may close after enumeration.
            }
            assertFalse("Lingering weight descriptor", retained(path))
        }
    }
}
