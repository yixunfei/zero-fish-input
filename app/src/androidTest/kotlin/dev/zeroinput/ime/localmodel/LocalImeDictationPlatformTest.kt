package dev.zeroinput.ime.localmodel

import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import java.util.concurrent.TimeUnit

/** Exercise the production hold, model lease and commit path using only the reviewed public recording. */
@RunWith(AndroidJUnit4::class)
class LocalImeDictationPlatformTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val main = Handler(Looper.getMainLooper())
    private val id = LocalModelCatalog.DICTATION_ID

    @Test fun publicMandarinCommitsOnceAndDiscardsRevokedResults() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicDictationDeliveryProbe") == "true")
        val fixtures = app.noBackupFilesDir.resolve("local-model-cpu-probe")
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
        } finally {
            assertTrue(root.deleteRecursively())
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
                val final = if (earlyRelease || invalidate) LocalImeDictation.State.IDLE else LocalImeDictation.State.UNAVAILABLE
                assertEquals(listOf(LocalImeDictation.State.PREPARING, final), states)
            } finally { instrumentation.runOnMainSync(dictation::cancel) }
        }
    }

    private fun exercise(models: LocalModels, wave: File, scenario: Scenario) {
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
                instrumentation.runOnMainSync {
                    dictation.begin({ active }) { text ->
                        commits++
                        matched = text == "开放时间早上9点至下午5点。"
                        true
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
                assertTrue(microphone.captured?.all { it == 0.toShort() } == true)
            } finally {
                instrumentation.runOnMainSync(dictation::cancel)
                microphone.close()
            }
        }
    }

    private enum class Scenario { RELEASED, EDITOR_CHANGED, CANCELLED, CANCEL_AFTER_RELEASE }

    private class PublicRecording(private val pcm: ShortArray) : DictationMicrophone {
        val consumed = CountDownLatch(1)
        var captured: ShortArray? = null
            private set

        override fun start() = Unit

        override fun read(samples: ShortArray, offset: Int, maximum: Int): Int {
            captured = samples
            val count = minOf(maximum, pcm.size - offset)
            if (count == 0) consumed.countDown()
            pcm.copyInto(samples, offset, offset, offset + count)
            return count
        }

        override fun close() { pcm.fill(0) }
    }
}
