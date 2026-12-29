package dev.zeroinput.ime.localmodel

import android.app.Application
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.View
import android.view.inputmethod.BaseInputConnection
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.input.AndroidEditorConnection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class LocalImeDictationTest {
    @Test fun lostEditorReplyNeverRequestsAnotherRecordingOrModelSetup() {
        var attempts = 0
        val platform = object : BaseInputConnection(View(RuntimeEnvironment.getApplication()), false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                attempts++
                error("Missing editor reply")
            }
        }
        val editor = AndroidEditorConnection { platform }
        val reply = editor.commitPanelTextResult("fixture")
        assertEquals(LocalImeDictation.State.COMMIT_UNCERTAIN, LocalImeDictation.State.afterCommit(reply))
        assertEquals(1, attempts)
        assertEquals(LocalImeDictation.State.COMMIT_REJECTED, LocalImeDictation.State.afterCommit(CommitTextResult.REJECTED))
        assertEquals(LocalImeDictation.State.IDLE, LocalImeDictation.State.afterCommit(CommitTextResult.ACCEPTED))
    }

    @Test fun fatalRecognitionFailureDeliversUnavailableAndReleasesTheSlotBeforePropagating() {
        val failure = AssertionError("Public recognition fixture")
        val escaped = CountDownLatch(1)
        val observed = AtomicReference<Throwable>()
        val context = RuntimeEnvironment.getApplication()
        LocalModels(context, isLowMemory = {
            Thread.currentThread().uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, error ->
                observed.set(error)
                escaped.countDown()
            }
            throw failure
        }).use { models ->
            markDictationInstalled(models)
            val states = mutableListOf<LocalImeDictation.State>()
            var commits = 0
            val dictation = LocalImeDictation(context, models, Handler(Looper.getMainLooper()), { state, _ ->
                assertSame(Looper.getMainLooper(), Looper.myLooper())
                states.add(state)
            }, openMicrophone = { error("Capture must not start") })
            dictation.begin({ true }) { commits++; CommitTextResult.ACCEPTED }

            assertTrue(escaped.await(5, TimeUnit.SECONDS))
            ShadowLooper.idleMainLooper()

            assertSame(failure, observed.get())
            assertEquals(listOf(LocalImeDictation.State.PREPARING, LocalImeDictation.State.UNAVAILABLE), states)
            assertEquals(0, commits)
            assertNull(models.worker.activeModelId())
            dictation.cancel()
            assertEquals(2, states.size)
            val next = CountDownLatch(1)
            assertNotNull(models.worker.submit("public-next-task", 5_000) { next.countDown() })
            assertTrue(next.await(5, TimeUnit.SECONDS))
        }
    }

    @Test fun rejectedTerminalDeliveryDiscardsRecordingWithoutWorkerUiCallbacks() {
        val owner = HandlerThread("public-quit-dictation-owner").apply { start() }
        val handler = Handler(owner.looper)
        owner.quit()
        owner.join(5_000)
        val released = CountDownLatch(1)
        val context = RuntimeEnvironment.getApplication()
        LocalModels(context, isLowMemory = { true }).use { models ->
            markDictationInstalled(models)
            val states = mutableListOf<LocalImeDictation.State>()
            val dictation = LocalImeDictation(context, models, handler, { state, _ ->
                assertSame(Looper.getMainLooper(), Looper.myLooper())
                states.add(state)
            })
            models.worker.observeUsage { if (models.worker.activeModelId() == null) released.countDown() }.use {
                dictation.begin({ true }) { error("Rejected delivery must never commit") }
                assertTrue(released.await(5, TimeUnit.SECONDS))
            }

            dictation.cancel()
            assertEquals(listOf(LocalImeDictation.State.PREPARING), states)
            assertNull(models.worker.activeModelId())
        }
    }

    // Only the public installation metadata is needed. Recognition fails before opening model files.
    private fun markDictationInstalled(models: LocalModels) {
        val release = LocalModelCatalog.entries.single { it.release.id == LocalModelCatalog.DICTATION_ID }.release
        val field = LocalModels::class.java.getDeclaredField("installations").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val installations = field.get(models) as AtomicReference<Map<String, LocalModelStore.Status>>
        installations.set(mapOf(release.id to LocalModelStore.Status(release, failedCheck = false)))
    }
}
