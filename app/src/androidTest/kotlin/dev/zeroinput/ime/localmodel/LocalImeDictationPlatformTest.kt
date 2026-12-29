package dev.zeroinput.ime.localmodel

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.ContextWrapper
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.core.InputSessionController
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import dev.zeroinput.ime.input.AndroidEditorConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Exercise the production hold, model lease and commit path with public or synthetic PCM. */
@RunWith(AndroidJUnit4::class)
class LocalImeDictationPlatformTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val main = Handler(Looper.getMainLooper())
    private val id = LocalModelCatalog.DICTATION_ID

    @Test fun scoreStorageRejectsInvalidFramesAndRecoversAfterDecoderFailure() {
        val features = SenseVoiceFeatures()
        for (rows in listOf(Int.MIN_VALUE, 0, 4, 505, Int.MAX_VALUE)) {
            assertNull(features.withScores(rows) { error("Unexpected allocation") })
        }
        val failure = IllegalStateException()
        val result = runCatching {
            features.withScores(5) { buffer ->
                assertTrue(buffer.isDirect)
                assertEquals(5 * 25_055 * Float.SIZE_BYTES, buffer.capacity())
                buffer.putFloat(0, 1f)
                throw failure
            }
        }
        assertTrue(result.exceptionOrNull() === failure)
        assertEquals("ok", features.withScores(5) { buffer ->
            assertEquals(0f, buffer.getFloat(0), 0f)
            "ok"
        })
    }

    @Test fun releaseWhileThePublicGraphIsStillLoading() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicDictationLoading") == "true")
        requireOffline()
        withPublicSpeech(app.noBackupFilesDir.resolve("local-model-cpu-probe")) { models, wave ->
            for (end in LoadingEnd.entries) {
                requireOffline()
                checkLoadingRelease(models, wave, end)
            }
        }
    }

    private enum class LoadingEnd {
        PRESSURE_WHILE_HELD, PRESSURE_WHILE_LOADING, DELIVER, CANCEL, REVOKE_BEFORE_RELEASE, REVOKE_WHILE_LOADING
    }

    // Accelerate only the public audio source. Require actual overlap with native loading.
    @Suppress("DEPRECATION")
    private fun checkLoadingRelease(models: LocalModels, wave: File, end: LoadingEnd) {
        val microphone = PublicRecording(readPublicLocalModelPcm(wave))
        val idle = CountDownLatch(1)
        val states = mutableListOf<LocalImeDictation.State>()
        var valid = true
        var commits = 0
        var matched = false
        var loadingAt = 0L
        var transcribingAt = 0L
        var completedAt = 0L
        val dictation = LocalImeDictation(app, models, main, { state, _ ->
            if (state != states.lastOrNull()) states.add(state)
            when (state) {
                LocalImeDictation.State.LOADING -> loadingAt = SystemClock.elapsedRealtimeNanos()
                LocalImeDictation.State.TRANSCRIBING -> transcribingAt = SystemClock.elapsedRealtimeNanos()
                LocalImeDictation.State.IDLE -> completedAt = SystemClock.elapsedRealtimeNanos()
                else -> Unit
            }
        }, openMicrophone = { microphone })
        models.worker.observeUsage { if (models.worker.activeModelId() == null) idle.countDown() }.use {
            try {
                instrumentation.runOnMainSync {
                    dictation.begin({ valid }) { text ->
                        commits++
                        matched = text == "开放时间早上9点至下午5点。"
                        CommitTextResult.ACCEPTED
                    }
                }
                assertTrue(microphone.consumed.await(15, TimeUnit.SECONDS))
                val revokedEarly = end == LoadingEnd.REVOKE_BEFORE_RELEASE
                val held = end == LoadingEnd.PRESSURE_WHILE_HELD
                val pressure = held || end == LoadingEnd.PRESSURE_WHILE_LOADING
                instrumentation.runOnMainSync {
                    val application = app.applicationContext as Application
                    if (held) {
                        assertEquals(LocalImeDictation.State.RECORDING, states.last())
                        application.onLowMemory()
                        return@runOnMainSync
                    }
                    if (revokedEarly) valid = false
                    dictation.release()
                    dictation.release()
                    assertEquals(if (revokedEarly) LocalImeDictation.State.IDLE else LocalImeDictation.State.LOADING,
                        states.last())
                    assertEquals(0, commits)
                    when {
                        end == LoadingEnd.CANCEL -> dictation.cancel()
                        end == LoadingEnd.REVOKE_WHILE_LOADING -> valid = false
                        end == LoadingEnd.PRESSURE_WHILE_LOADING ->
                            application.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
                    }
                }
                assertTrue(idle.await(60, TimeUnit.SECONDS))
                instrumentation.waitForIdleSync()
                val deliver = end == LoadingEnd.DELIVER
                val expected = mutableListOf(LocalImeDictation.State.PREPARING, LocalImeDictation.State.RECORDING)
                if (!revokedEarly && !held) expected.add(LocalImeDictation.State.LOADING)
                if (deliver) expected.add(LocalImeDictation.State.TRANSCRIBING)
                if (pressure) {
                    // Releasing after a forced stop must not dispatch recognition or clear the error.
                    instrumentation.runOnMainSync(dictation::release)
                    assertTrue(models.isInstalled(id))
                }
                expected.add(if (pressure) LocalImeDictation.State.LOW_MEMORY else LocalImeDictation.State.IDLE)
                assertEquals(expected, states)
                assertEquals(if (deliver) 1 else 0, commits)
                assertEquals(deliver, matched)
                assertTrue(microphone.captured?.all { it == 0.toShort() } == true)
                if (deliver) instrumentation.sendStatus(2, android.os.Bundle().apply {
                    putLong("public_load_wait_us", (transcribingAt - loadingAt) / 1_000)
                    putLong("public_transcribe_us", (completedAt - transcribingAt) / 1_000)
                })
            } finally {
                instrumentation.runOnMainSync(dictation::cancel)
                microphone.close()
            }
        }
    }

    @Test fun revokedHoldClosesCaptureWithoutReleaseAndCannotResume() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicDictationDeliveryProbe") == "true")
        requireOffline()
        withPublicSpeech(app.noBackupFilesDir.resolve("local-model-cpu-probe")) { models, wave ->
            verifyRevocationDuringStartup(models)
            val microphone = PublicRecording(readPublicLocalModelPcm(wave))
            val idle = CountDownLatch(1)
            val states = mutableListOf<LocalImeDictation.State>()
            var valid = true
            var commits = 0
            val dictation = LocalImeDictation(app, models, main, { state, _ ->
                if (state != LocalImeDictation.State.RECORDING || state != states.lastOrNull()) states.add(state)
            }, { microphone })
            models.worker.observeUsage { if (models.worker.activeModelId() == null) idle.countDown() }.use {
                try {
                    onMain { dictation.begin({ valid }) { commits++; CommitTextResult.ACCEPTED } }
                    assertTrue(microphone.consumed.await(15, TimeUnit.SECONDS))
                    onMain {
                        assertEquals(LocalImeDictation.State.RECORDING, states.last())
                        valid = false
                    }
                    // No lifecycle callback or touch-up arrives while the editor is ineligible.
                    assertTrue(microphone.closed.await(5, TimeUnit.SECONDS))
                    onMain {
                        assertEquals(LocalImeDictation.State.IDLE, states.last())
                        valid = true
                        dictation.release()
                    }
                    assertTrue(idle.await(60, TimeUnit.SECONDS))
                    onMain {
                        assertEquals(listOf(LocalImeDictation.State.PREPARING, LocalImeDictation.State.RECORDING,
                            LocalImeDictation.State.IDLE), states)
                        assertEquals(0, commits)
                    }
                    assertTrue(microphone.captured?.all { it == 0.toShort() } == true)
                } finally {
                    onMain { dictation.cancel() }
                    microphone.close()
                }
            }
            exercise(models, wave, Scenario.RELEASED)
        }
    }

    private fun verifyRevocationDuringStartup(models: LocalModels) {
        val idle = CountDownLatch(1)
        var valid = true
        var reads = 0
        var closes = 0
        var commits = 0
        val states = mutableListOf<LocalImeDictation.State>()
        val microphone = object : DictationMicrophone {
            override fun start() = onMain { valid = false }
            override fun read(samples: ShortArray, offset: Int, maximum: Int): Int {
                reads++
                return -1
            }
            override fun close() { closes++ }
        }
        val dictation = LocalImeDictation(app, models, main, { state, _ -> states.add(state) }, { microphone })
        models.worker.observeUsage { if (models.worker.activeModelId() == null) idle.countDown() }.use {
            try {
                onMain { dictation.begin({ valid }) { commits++; CommitTextResult.ACCEPTED } }
                assertTrue(idle.await(15, TimeUnit.SECONDS))
                onMain {
                    valid = true
                    dictation.release()
                    assertEquals(listOf(LocalImeDictation.State.PREPARING, LocalImeDictation.State.IDLE), states)
                    assertEquals(0, commits)
                }
                assertEquals(1, closes)
                assertEquals(0, reads)
            } finally { onMain { dictation.cancel() } }
        }
    }

    @Test fun stationaryBackgroundNeverReachesTheEditorAndTheNextHoldWorks() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicDictationDeliveryProbe") == "true")
        withPublicSpeech(app.noBackupFilesDir.resolve("local-model-cpu-probe")) { models, wave ->
            var seed = 12345
            val hiss = ShortArray(2 * DICTATION_SAMPLE_RATE) {
                seed = 1664525 * seed + 1013904223
                ((seed ushr 22) - 512).toShort()
            }
            val hum = ShortArray(hiss.size) { (500 * kotlin.math.sin(it * Math.PI / 160)).toInt().toShort() }
            val padded = ShortArray(hiss.size + 20_000).also { hiss.copyInto(it, 9_003) }
            val clips = listOf(hiss, hum, padded, ShortArray(hiss.size) { 500 },
                ShortArray(hiss.size) { (hum[it] + (hiss[it].toInt() shr 3)).toShort() })
            val results = clips.map { backgroundHold(models, PublicRecording(it)) }
            assertEquals(0, results.sumOf { it.second })
            assertTrue(results.all { it.first == LocalImeDictation.State.NO_SPEECH })
            exercise(models, wave, Scenario.RELEASED)
        }
    }

    private fun backgroundHold(models: LocalModels, microphone: PublicRecording): Pair<LocalImeDictation.State?, Int> {
        val idle = CountDownLatch(1)
        var state: LocalImeDictation.State? = null
        var commits = 0
        val dictation = LocalImeDictation(app, models, main, { next, _ -> state = next }, { microphone })
        models.worker.observeUsage { if (models.worker.activeModelId() == null) idle.countDown() }.use {
            try {
                instrumentation.runOnMainSync { dictation.begin({ true }) { commits++; CommitTextResult.ACCEPTED } }
                assertTrue(microphone.consumed.await(15, TimeUnit.SECONDS))
                instrumentation.runOnMainSync {
                    assertEquals(LocalImeDictation.State.RECORDING, state)
                    dictation.release()
                }
                assertTrue(idle.await(60, TimeUnit.SECONDS))
                instrumentation.waitForIdleSync()
                assertTrue(microphone.captured?.all { it == 0.toShort() } == true)
                return state to commits
            } finally {
                instrumentation.runOnMainSync(dictation::cancel)
                microphone.close()
            }
        }
    }

    @Test fun pendingDeletionPreventsASecondHoldFromOpeningTheMicrophone() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicDictationDeliveryProbe") == "true")
        withPublicSpeech(app.noBackupFilesDir.resolve("local-model-cpu-probe")) { models, _ ->
            val blocked = CountDownLatch(1)
            val resume = CountDownLatch(1)
            val removed = CountDownLatch(1)
            checkNotNull(models.verifyInstalled {
                blocked.countDown()
                resume.await(30, TimeUnit.SECONDS)
            })
            try {
                assertTrue(blocked.await(15, TimeUnit.SECONDS))
                val dictation = LocalImeDictation(app, models, main, { _, _ -> error("Unexpected capture state") },
                    openMicrophone = { error("Unexpected microphone") })
                instrumentation.runOnMainSync {
                    models.remove(id) { if (it) removed.countDown() }
                    dictation.begin({ true }) { error("Unexpected delivery") }
                    assertNull(models.worker.activeModelId())
                }
            } finally { resume.countDown() }
            assertTrue(removed.await(15, TimeUnit.SECONDS))
            assertNull(models.store.installed(id))
        }
    }

    @Test fun publicMandarinCommitsOnceAndDiscardsRevokedResults() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicDictationDeliveryProbe") == "true")
        withPublicSpeech(app.noBackupFilesDir.resolve("local-model-cpu-probe")) { models, wave ->
            for (scenario in Scenario.entries) exercise(models, wave, scenario)
            verifyPreparation(models, earlyRelease = true, invalidate = false)
            verifyPreparation(models, earlyRelease = false, invalidate = true)
            val table = checkNotNull(models.store.acquire(id) { false }).use { it.files.last() }
            RandomAccessFile(table, "rw").use {
                val first = it.readUnsignedByte()
                it.seek(0)
                it.write(first xor 1)
            }
            verifyPreparation(models, earlyRelease = false, invalidate = false)
            assertTrue(models.store.status(id).failedCheck)
        }
    }

    @Test fun measurePublicMandarinTwice() {
        val run = InstrumentationRegistry.getArguments().getString("publicDictationTiming")
        assumeTrue(run != null)
        check(checkNotNull(run).matches(Regex("[a-f0-9]{32}")))
        requireOffline()
        withPublicSpeech(app.noBackupFilesDir.resolve("speech-probe-$run")) { models, wave ->
            for (label in listOf("speech_first", "speech_repeat")) {
                requireOffline()
                if (Build.VERSION.SDK_INT >= 29) {
                    val power = checkNotNull(app.getSystemService(PowerManager::class.java))
                    check(power.currentThermalStatus in 0 until PowerManager.THERMAL_STATUS_SEVERE)
                }
                measureHold(models, wave, label)
            }
        }
        requireOffline()
    }

    private fun requireOffline() {
        val command = instrumentation.uiAutomation.executeShellCommand("dumpsys connectivity")
        check(ParcelFileDescriptor.AutoCloseInputStream(command).bufferedReader().useLines { lines ->
            lines.any { it.trim() == "Active default network: none" }
        }) { "Disconnect the test device first" }
    }

    private fun withPublicSpeech(fixtures: File, run: (LocalModels, File) -> Unit) {
        val wave = fixtures.resolve("zh.wav")
        check(wave.length() == 178_988L)
        check(MessageDigest.getInstance("SHA-256").digest(wave.readBytes()).modelHex() ==
            "b77f1794fe374a0ba1ee1dc458bfaf9349496cbbfc32780c50ba3c5a7ad8e373")
        val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "dictation-delivery-").toFile()
        val isolated = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = root
        }
        try {
            LocalModels(isolated).use { models ->
                val release = LocalModelCatalog.entries.single { it.release.id == id }.release
                models.store.install(release, { fixtures.resolve(it.name).inputStream() }, {}, { false }, {})
                val ready = CountDownLatch(1)
                models.observe { if (models.isInstalled(id)) ready.countDown() }.use {
                    models.refresh()
                    assertTrue(ready.await(10, TimeUnit.SECONDS))
                }
                run(models, wave)
            }
        } finally {
            assertTrue(root.deleteRecursively())
        }
    }

    private fun measureHold(models: LocalModels, wave: File, name: String) {
        val microphone = PublicRecording(readPublicLocalModelPcm(wave), paced = true)
        val idle = CountDownLatch(1)
        val finished = CountDownLatch(1)
        var pressed = 0L
        var started = 0L
        var released = 0L
        var transcribing = 0L
        var committed = 0L
        var commits = 0
        var matched = false
        var waiting = false
        val dictation = LocalImeDictation(app, models, main, { state, _ ->
            val now = SystemClock.elapsedRealtimeNanos()
            when (state) {
                LocalImeDictation.State.RECORDING -> if (started == 0L) started = now
                LocalImeDictation.State.LOADING -> waiting = true
                LocalImeDictation.State.TRANSCRIBING -> transcribing = now
                LocalImeDictation.State.IDLE -> finished.countDown()
                else -> Unit
            }
        }, openMicrophone = { microphone })
        models.worker.observeUsage { if (models.worker.activeModelId() == null) idle.countDown() }.use {
            try {
                samplePublicModel(name) { report ->
                    instrumentation.runOnMainSync {
                        pressed = SystemClock.elapsedRealtimeNanos()
                        dictation.begin({ true }) { text ->
                            committed = SystemClock.elapsedRealtimeNanos()
                            commits++
                            matched = text == "开放时间早上9点至下午5点。"
                            CommitTextResult.ACCEPTED
                        }
                    }
                    check(microphone.consumed.await(25, TimeUnit.SECONDS))
                    instrumentation.runOnMainSync {
                        released = SystemClock.elapsedRealtimeNanos()
                        dictation.release()
                    }
                    check(idle.await(60, TimeUnit.SECONDS) && finished.await(5, TimeUnit.SECONDS))
                    instrumentation.waitForIdleSync()
                    check(commits == 1 && matched && microphone.captured?.all { it == 0.toShort() } == true)
                    check(pressed <= started && started < released && released <= transcribing && transcribing <= committed)
                    report.putLong("${name}_prepare_us", (started - pressed) / 1_000)
                    report.putLong("${name}_hold_us", (released - started) / 1_000)
                    report.putLong("${name}_release_to_commit_us", (committed - released) / 1_000)
                    report.putLong("${name}_transcribing_us", (committed - transcribing) / 1_000)
                    report.putInt("${name}_loading_after_release", if (waiting) 1 else 0)
                }
            } finally {
                instrumentation.runOnMainSync(dictation::cancel)
                microphone.close()
            }
        }
    }

    private fun verifyPreparation(models: LocalModels, earlyRelease: Boolean, invalidate: Boolean) {
        val idle = CountDownLatch(1)
        val states = mutableListOf<LocalImeDictation.State>()
        var opens = 0
        var valid = true
        val dictation = LocalImeDictation(app, models, main, { state, _ -> states.add(state) },
            openMicrophone = { opens++; null })
        models.worker.observeUsage { if (models.worker.activeModelId() == null) idle.countDown() }.use {
            try {
                instrumentation.runOnMainSync {
                    dictation.begin({ valid }) { error("Unexpected delivery") }
                    valid = !invalidate
                    if (earlyRelease) dictation.release()
                }
                assertTrue(idle.await(15, TimeUnit.SECONDS))
                instrumentation.waitForIdleSync()
                assertEquals(0, opens)
                val final = if (earlyRelease || invalidate) LocalImeDictation.State.IDLE else LocalImeDictation.State.MODEL_UNAVAILABLE
                assertEquals(listOf(LocalImeDictation.State.PREPARING, final), states)
            } finally { instrumentation.runOnMainSync(dictation::cancel) }
        }
    }

    private fun <T> onMain(action: () -> T): T {
        val task = FutureTask { action() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun composingEditor() = onMain {
        val graph = (app.applicationContext as ZeroInputApplication).graph
        val editor = EditText(app).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText("前后")
            setSelection(1)
        }
        val info = EditorInfo()
        val connection = checkNotNull(editor.onCreateInputConnection(info))
        val input = InputSessionController(AndroidEditorConnection(1, 1) { connection },
            graph::createImmediateEngine, graph.personalization)
        input.start(info, InputLanguage.CHINESE, PrivacyConfiguration(learningEnabled = false))
        "ni".forEach { input.handle(InputCommand.Text(it.toString())) }
        editor to input
    }

    private fun exercise(models: LocalModels, wave: File, scenario: Scenario) {
        val (editor, input) = composingEditor()
        val microphone = PublicRecording(readPublicLocalModelPcm(wave))
        val idle = CountDownLatch(1)
        var active = true
        var transcribing = false
        var commits = 0
        var matched = false
        val states = mutableListOf<LocalImeDictation.State>()
        val dictation = LocalImeDictation(app, models, main, { state, _ ->
            states.add(state)
            if (state == LocalImeDictation.State.TRANSCRIBING) {
                transcribing = true
                if (scenario == Scenario.EDITOR_CHANGED) active = false
            }
        }, openMicrophone = { microphone })
        models.worker.observeUsage { if (models.worker.activeModelId() == null) idle.countDown() }.use {
            try {
                onMain {
                    dictation.begin({ active }) { text ->
                        commits++
                        matched = text == "开放时间早上9点至下午5点。"
                        input.commitLocalDictation(text)
                    }
                }
                assertTrue(microphone.consumed.await(10, TimeUnit.SECONDS))
                assertNull(models.worker.submitText("qwen3-0-6b", 1_000) {})
                instrumentation.waitForIdleSync()
                assertEquals(listOf(LocalImeDictation.State.PREPARING, LocalImeDictation.State.RECORDING), states.take(2))
                assertEquals(0, commits)
                if (scenario == Scenario.RELEASED) android.os.SystemClock.sleep(2_000)
                val releaseTime = android.os.SystemClock.elapsedRealtime()
                instrumentation.runOnMainSync {
                    if (scenario == Scenario.CANCELLED) dictation.cancel()
                    dictation.release()
                    dictation.release()
                    assertEquals(if (scenario == Scenario.CANCELLED) 0 else 1,
                        states.count { it == LocalImeDictation.State.LOADING || it == LocalImeDictation.State.TRANSCRIBING })
                    if (scenario == Scenario.CANCEL_AFTER_RELEASE) dictation.cancel()
                }
                assertTrue(idle.await(60, TimeUnit.SECONDS))
                // Completion is posted before the reservation is released. Drain that callback on its owner thread.
                instrumentation.waitForIdleSync()
                if (scenario == Scenario.RELEASED) instrumentation.sendStatus(2, android.os.Bundle().apply {
                    putLong("release_to_idle_ms", android.os.SystemClock.elapsedRealtime() - releaseTime)
                })
                if (scenario != Scenario.CANCEL_AFTER_RELEASE) assertEquals(scenario != Scenario.CANCELLED, transcribing)
                if (scenario == Scenario.CANCEL_AFTER_RELEASE) assertEquals(LocalImeDictation.State.IDLE, states.last())
                assertEquals(if (scenario == Scenario.RELEASED) 1 else 0, commits)
                assertEquals(scenario == Scenario.RELEASED, matched)
                onMain {
                    val delivered = scenario == Scenario.RELEASED
                    val expected = if (delivered) "前ni开放时间早上9点至下午5点。后" else "前ni后"
                    assertTrue(editor.text.toString() == expected)
                    assertEquals(expected.length - 1, editor.selectionStart)
                    assertEquals(!delivered, input.state.snapshot.isComposing)
                }
                assertTrue(microphone.captured?.all { it == 0.toShort() } == true)
            } finally {
                instrumentation.runOnMainSync {
                    dictation.cancel()
                    input.close()
                }
                microphone.close()
            }
        }
    }

    private enum class Scenario { RELEASED, EDITOR_CHANGED, CANCELLED, CANCEL_AFTER_RELEASE }

    private class PublicRecording(private val pcm: ShortArray, private val paced: Boolean = false) : DictationMicrophone {
        val consumed = CountDownLatch(1)
        val closed = CountDownLatch(1)
        var captured: ShortArray? = null
            private set

        private var start = 0L
        override fun start() { start = SystemClock.elapsedRealtime() }

        override fun read(samples: ShortArray, offset: Int, maximum: Int): Int {
            captured = samples
            val count = minOf(maximum, pcm.size - offset)
            if (paced && count > 0) {
                val due = start + (offset + count) * 1_000L / DICTATION_SAMPLE_RATE
                SystemClock.sleep((due - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            }
            if (count == 0) consumed.countDown()
            pcm.copyInto(samples, offset, offset, offset + count)
            return count
        }

        override fun close() {
            pcm.fill(0)
            closed.countDown()
        }
    }
}
