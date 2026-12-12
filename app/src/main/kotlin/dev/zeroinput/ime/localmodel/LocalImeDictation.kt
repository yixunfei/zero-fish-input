package dev.zeroinput.ime.localmodel

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import dev.zeroinput.ai.api.AiRequestHandle
import java.util.concurrent.CancellationException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Authorization and editor callbacks stay on the IME main thread. */
internal class LocalImeDictation(
    context: Context,
    private val models: LocalModels,
    private val main: Handler,
    private val render: (State, Int) -> Unit,
    private val openMicrophone: () -> DictationMicrophone? = { AndroidDictationMicrophone.open(context.applicationContext) },
) {
    private var nextToken = 0L
    private var current: Recording? = null

    fun begin(active: () -> Boolean, commit: (String) -> Boolean) {
        cancel()
        if (!active() || !models.isInstalled(LocalModelCatalog.DICTATION_ID)) return
        val token = ++nextToken
        val hold = DictationHold(SystemClock::elapsedRealtime)
        val handle = models.worker.submit(LocalModelCatalog.DICTATION_ID, 75_000) { task ->
            val result = recognize(token, hold, task)
            main.post {
                complete(token, when (task.stopReason) {
                    LocalModelExecutor.Task.Stop.LOW_MEMORY -> Outcome.Failed(State.LOW_MEMORY)
                    null -> result
                    else -> Outcome.Failed(State.UNAVAILABLE)
                })
            }
        }
        if (handle == null) {
            render(State.BUSY, 0)
            return
        }
        current = Recording(token, hold, handle, active, commit)
        render(State.PREPARING, 0)
    }

    fun release() {
        val recording = current ?: return
        if (recording.started == null) return cancel()
        if (recording.hold.stopped() != null) return
        recording.hold.release()
        main.removeCallbacks(timer)
        recording.waitingForModel = recording.loading()
        render(if (recording.waitingForModel) State.LOADING else State.TRANSCRIBING, 0)
    }

    fun cancel() {
        val recording = current ?: return
        current = null
        main.removeCallbacks(timer)
        recording.hold.cancel()
        recording.handle.cancel()
        render(State.IDLE, 0)
    }

    private fun recognize(token: Long, hold: DictationHold, task: LocalModelExecutor.Task): Outcome {
        return try {
            if (task.cancelled) return Outcome.Failed(State.IDLE)
            if (!models.hasRuntimeMemory()) return Outcome.Failed(State.LOW_MEMORY)
            val lease = models.acquireForInference(LocalModelCatalog.DICTATION_ID, task)
                ?: return Outcome.Failed(State.UNAVAILABLE)
            lease.use {
                if (task.cancelled || hold.stopped() != null) return Outcome.Failed(State.IDLE)
                if (!models.hasRuntimeMemory()) return Outcome.Failed(State.LOW_MEMORY)
                if (!stillHeld(token)) return Outcome.Failed(State.IDLE)
                SenseVoiceWarmup().use { warmup ->
                    models.watchRuntimeMemory(task).use { captureAndTranscribe(token, hold, task, lease, warmup) }
                }
            }
        } catch (_: CancellationException) {
            Outcome.Failed(State.IDLE)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            Outcome.Failed(State.IDLE)
        } catch (_: Exception) {
            Outcome.Failed(State.UNAVAILABLE)
        } catch (_: LinkageError) {
            Outcome.Failed(State.UNAVAILABLE)
        }
    }

    // Only the worker waits. An overdue editor check cannot authorize a later recording.
    private fun stillHeld(token: Long): Boolean {
        val check = FutureTask {
            val recording = current
            recording?.token == token && recording.hold.stopped() == null && recording.active()
        }
        if (!main.post(check)) return false
        return try { check.get(1, TimeUnit.SECONDS) } finally {
            check.cancel(false)
            main.removeCallbacks(check)
        }
    }

    private fun captureAndTranscribe(token: Long, hold: DictationHold, task: LocalModelExecutor.Task,
        lease: LocalModelStore.Lease, warmup: SenseVoiceWarmup): Outcome {
        val capture = DictationCapture(openMicrophone).record(hold, started = { time ->
            warmup.start(lease.files, task)
            main.post {
                val recording = current?.takeIf { it.token == token } ?: return@post
                if (!recording.active() || task.cancelled) return@post cancel()
                recording.loading = { warmup.loading }
                recording.started = time
                tick(token)
            }
        }) { !task.cancelled }
        return when (capture) {
            DictationCaptureResult.Cancelled -> Outcome.Failed(State.IDLE)
            DictationCaptureResult.NoSpeech -> Outcome.Failed(State.NO_SPEECH)
            DictationCaptureResult.TimedOut -> Outcome.Failed(State.TOO_LONG)
            DictationCaptureResult.Unavailable -> Outcome.Failed(State.UNAVAILABLE)
            is DictationCaptureResult.Audio -> capture.use { audio ->
                if (task.cancelled) return Outcome.Failed(State.IDLE)
                if (!models.hasRuntimeMemory()) return Outcome.Failed(State.LOW_MEMORY)
                // While waiting on native initialization no decoder is reading this buffer yet.
                val recognizer = task.registerCancellation { audio.close() }.use { warmup.awaitReady() }
                    ?: return Outcome.Failed(State.UNAVAILABLE)
                if (task.cancelled) return Outcome.Failed(State.IDLE)
                if (!models.hasRuntimeMemory()) return Outcome.Failed(State.LOW_MEMORY)
                main.post {
                    val recording = current
                    if (recording?.token == token && recording.waitingForModel) render(State.TRANSCRIBING, 0)
                }
                val text = recognizer.transcribe(audio)
                if (text == null) Outcome.Failed(State.UNAVAILABLE) else Outcome.Transcript(text)
            }
        }
    }

    private fun complete(token: Long, outcome: Outcome) {
        val recording = current?.takeIf { it.token == token } ?: return
        current = null
        main.removeCallbacks(timer)
        if (!recording.active()) { render(State.IDLE, 0); return }
        when (outcome) {
            is Outcome.Failed -> render(outcome.state, 0)
            is Outcome.Transcript -> render(if (recording.commit(outcome.text)) State.IDLE else State.UNAVAILABLE, 0)
        }
    }

    private val timer = Runnable { current?.let { tick(it.token) } }

    private fun tick(token: Long) {
        val recording = current?.takeIf { it.token == token } ?: return
        if (recording.hold.stopped() != null) return
        val start = recording.started ?: return
        val seconds = ((SystemClock.elapsedRealtime() - start) / 1_000).toInt().coerceIn(0, 30)
        render(State.RECORDING, seconds)
        main.postDelayed(timer, 1_000)
    }

    private class Recording(val token: Long, val hold: DictationHold, val handle: AiRequestHandle,
        val active: () -> Boolean, val commit: (String) -> Boolean, var started: Long? = null) {
        var loading: () -> Boolean = { false }
        var waitingForModel = false
    }

    private sealed interface Outcome {
        class Transcript(val text: String) : Outcome
        class Failed(val state: State) : Outcome
    }

    enum class State { IDLE, PREPARING, RECORDING, LOADING, TRANSCRIBING, NO_SPEECH, TOO_LONG, BUSY, UNAVAILABLE, LOW_MEMORY }
}
