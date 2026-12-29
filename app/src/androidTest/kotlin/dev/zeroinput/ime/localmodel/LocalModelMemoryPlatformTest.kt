package dev.zeroinput.ime.localmodel

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ai.api.AiAction
import dev.zeroinput.ai.api.AiProviderError
import dev.zeroinput.ai.api.AiStreamEvent
import dev.zeroinput.ai.api.LocalTextRequest
import dev.zeroinput.ime.core.CommitTextResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class LocalModelMemoryPlatformTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val main = Handler(Looper.getMainLooper())
    private val text = LocalModelCatalog.entries.single { it.release.id == "qwen3-0-6b" }
    private val speech = LocalModelCatalog.entries.single { it.release.id == LocalModelCatalog.DICTATION_ID }

    @Suppress("DEPRECATION")
    @Test fun memorySignalsRespectReaderLifetimeAndIgnoreUiVisibility() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("localModelLowMemoryProbe") == "true")
        val application = app.applicationContext as Application
        val old = LocalModelExecutor.Task(text.release.id, LocalModelExecutor.Kind.CHAT)
        val voice = LocalModelExecutor.Task(speech.release.id)
        LocalModels(app, isLowMemory = { false }).use { models ->
            val staleCalls = AtomicInteger()
            old.registerCancellation { staleCalls.incrementAndGet() }.use {
                models.watchRuntimeMemory(old).use {
                    instrumentation.runOnMainSync {
                        application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
                        application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
                        application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
                    }
                    assertFalse(old.cancelled)
                }
                models.watchRuntimeMemory(voice).use {
                    instrumentation.runOnMainSync { application.onLowMemory() }
                    assertEquals(LocalModelExecutor.Task.Stop.LOW_MEMORY, voice.stopReason)
                    assertFalse(old.cancelled)
                    assertEquals(0, staleCalls.get())
                }
            }
            val cancelled = LocalModelExecutor.Task(text.release.id, LocalModelExecutor.Kind.CHAT)
            models.watchRuntimeMemory(cancelled).use {
                cancelled.cancel()
                instrumentation.runOnMainSync { application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) }
                assertEquals(LocalModelExecutor.Task.Stop.CANCELLED, cancelled.stopReason)
            }
        }
    }

    @Test fun lowMemoryStopsHeavyWorkAndKeepsVerifiedModels() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("localModelLowMemoryProbe") == "true")
        val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "model-pressure-").toFile()
        val isolated = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = root
        }
        try {
            val allowedChecks = AtomicInteger()
            LocalModels(isolated, isLowMemory = { allowedChecks.getAndDecrement() <= 0 }).use { models ->
                installFixtures(models)
                awaitInstalled(models, text, speech)
                verifyTextPressure(models, allowedChecks)
            }
            LocalModels(isolated, isLowMemory = { true }).use { models ->
                awaitInstalled(models, speech)
                verifyDictationRefusesToRecord(models)
            }
            val synthetic = AudibleFixture()
            LocalModels(isolated, isLowMemory = { synthetic.ready.count == 0L }).use { models ->
                awaitInstalled(models, speech)
                verifyDictationDiscardsRecordedAudio(models, synthetic)
            }
            val pressure = AtomicBoolean()
            LocalModels(isolated, isLowMemory = pressure::get).use { models ->
                awaitInstalled(models, speech, text)
                verifyPressureWhileHoldingAndSwitchToText(models, pressure)
            }
        } finally { assertTrue(root.deleteRecursively()) }
    }

    private fun installFixtures(models: LocalModels) {
        val fixtures = app.noBackupFilesDir.resolve("local-model-cpu-probe")
        models.store.install(text.release, { fixtures.resolve(it.name).inputStream() },
            { GgufMetadata.verify(it, "qwen3") }, { false }, {})
        models.store.install(speech.release, { fixtures.resolve(it.name).inputStream() }, {}, { false }, {})
    }

    private fun awaitInstalled(models: LocalModels, vararg entries: LocalModelEntry) {
        val ready = CountDownLatch(1)
        models.observe { if (entries.all { models.isInstalled(it.release.id) }) ready.countDown() }.use {
            models.refresh()
            assertTrue(ready.await(15, TimeUnit.SECONDS))
        }
    }

    private fun verifyTextPressure(models: LocalModels, allowedChecks: AtomicInteger) {
        val request = LocalTextRequest(text.release.id, AiAction.ASK, "What is the capital of France?")
        val events = ArrayBlockingQueue<AiStreamEvent>(1)
        fun generate(input: LocalTextRequest = request): AiStreamEvent? {
            val handle = models.generate(input) { if (it != AiStreamEvent.LocalGenerating) events.offer(it) }
            return try { events.poll(40, TimeUnit.SECONDS) } finally { handle.cancel() }
        }
        assertTrue((generate() as? AiStreamEvent.Failed)?.error is AiProviderError.LowMemory)
        allowedChecks.set(1)
        assertTrue((generate() as? AiStreamEvent.Failed)?.error is AiProviderError.LowMemory)
        // Pass both preflight checks. Only the live native reader can trigger the third check.
        allowedChecks.set(2)
        val longRequest = LocalTextRequest(text.release.id, AiAction.ASK, "List the integers from 1 to 200 in order.")
        assertTrue((generate(longRequest) as? AiStreamEvent.Failed)?.error is AiProviderError.LowMemory)
        assertEquals(-1, allowedChecks.get())
        allowedChecks.set(Int.MAX_VALUE)
        assertTrue((generate() as? AiStreamEvent.Completed)?.text?.contains("Paris", ignoreCase = true) == true)
        assertEquals(text.release, models.store.installed(text.release.id))
    }

    private fun verifyDictationRefusesToRecord(models: LocalModels) {
        val microphoneOpened = AtomicBoolean()
        verifyDictationPressure(models, open = { microphoneOpened.set(true); null }) {}
        assertFalse(microphoneOpened.get())
    }

    private fun verifyDictationDiscardsRecordedAudio(models: LocalModels, fixture: AudibleFixture) {
        verifyDictationPressure(models, open = { fixture }) { dictation ->
            assertTrue(fixture.ready.await(5, TimeUnit.SECONDS))
            instrumentation.runOnMainSync(dictation::release)
        }
        assertTrue(fixture.buffer?.all { it == 0.toShort() } == true)
    }

    private fun verifyPressureWhileHoldingAndSwitchToText(models: LocalModels, pressure: AtomicBoolean) {
        val fixture = AudibleFixture()
        val idle = CountDownLatch(1)
        models.worker.observeUsage { if (models.worker.activeModelId() == null) idle.countDown() }.use {
            verifyDictationPressure(models, open = { fixture }) {
                assertTrue(fixture.ready.await(10, TimeUnit.SECONDS))
                assertEquals(speech.release.id, models.worker.activeModelId())
                // No release gesture. A live pressure check must stop the recorder itself.
                pressure.set(true)
                assertTrue("Recording continued under memory pressure", fixture.closed.await(5, TimeUnit.SECONDS))
            }
            assertTrue(idle.await(10, TimeUnit.SECONDS))
        }
        assertTrue(fixture.buffer?.all { it == 0.toShort() } == true)
        pressure.set(false)
        val events = ArrayBlockingQueue<AiStreamEvent>(1)
        val request = LocalTextRequest(text.release.id, AiAction.ASK, "What is the capital of France?")
        val handle = models.generate(request) { if (it != AiStreamEvent.LocalGenerating) events.offer(it) }
        try {
            val reply = events.poll(40, TimeUnit.SECONDS) as? AiStreamEvent.Completed
            assertTrue(reply?.text?.contains("Paris", ignoreCase = true) == true)
        } finally { handle.cancel() }
    }

    private fun verifyDictationPressure(models: LocalModels, open: () -> DictationMicrophone?,
        beforeResult: (LocalImeDictation) -> Unit) {
        val states = ArrayBlockingQueue<LocalImeDictation.State>(1)
        val inserted = AtomicBoolean()
        val dictation = LocalImeDictation(app, models, main, { state, _ ->
            when (state) {
                LocalImeDictation.State.PREPARING, LocalImeDictation.State.RECORDING,
                LocalImeDictation.State.LOADING, LocalImeDictation.State.TRANSCRIBING -> Unit
                else -> states.offer(state)
            }
        }, openMicrophone = open)
        try {
            instrumentation.runOnMainSync { dictation.begin({ true }) { inserted.set(true); CommitTextResult.ACCEPTED } }
            beforeResult(dictation)
            assertEquals(LocalImeDictation.State.LOW_MEMORY, states.poll(15, TimeUnit.SECONDS))
            assertFalse(inserted.get())
            assertEquals(speech.release, models.store.installed(speech.release.id))
        } finally { instrumentation.runOnMainSync(dictation::cancel) }
    }

    private class AudibleFixture : DictationMicrophone {
        val ready = CountDownLatch(1)
        val closed = CountDownLatch(1)
        var buffer: ShortArray? = null
            private set

        override fun start() = Unit

        override fun read(samples: ShortArray, offset: Int, maximum: Int): Int {
            buffer = samples
            if (offset >= 2_560) { ready.countDown(); return 0 }
            samples.fill(256, offset, offset + maximum)
            return maximum
        }

        override fun close() = closed.countDown()
    }
}
