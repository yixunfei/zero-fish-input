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
            }
        } finally {
            assertTrue(root.deleteRecursively())
        }
    }

    private fun exercise(models: LocalModels, wave: File, scenario: Scenario) {
        val microphone = PublicRecording(readPublicLocalModelPcm(wave))
        val idle = CountDownLatch(1)
        var active = true
        var transcribing = false
        var commits = 0
        var matched = false
        val dictation = LocalImeDictation(app, models, main, { state, _ ->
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
                assertEquals(0, commits)
                instrumentation.runOnMainSync {
                    if (scenario == Scenario.CANCELLED) dictation.cancel()
                    dictation.release()
                    dictation.release()
                }
                assertTrue(idle.await(60, TimeUnit.SECONDS))
                // Completion is posted before the reservation is released. Drain that callback on its owner thread.
                instrumentation.waitForIdleSync()
                assertEquals(scenario != Scenario.CANCELLED, transcribing)
                assertEquals(if (scenario == Scenario.RELEASED) 1 else 0, commits)
                assertEquals(scenario == Scenario.RELEASED, matched)
                assertTrue(microphone.captured?.all { it == 0.toShort() } == true)
            } finally {
                instrumentation.runOnMainSync(dictation::cancel)
                microphone.close()
            }
        }
    }

    private enum class Scenario { RELEASED, EDITOR_CHANGED, CANCELLED }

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
