package dev.zeroinput.ime.localmodel

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import dev.zeroinput.ai.api.AiRequestHandle
import dev.zeroinput.ime.core.CommitTextResult
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Authorization and editor callbacks stay on the IME main thread. */
internal class LocalImeDictation(
    context: Context,
    private val models: LocalModels,
    private val main: Handler,
    private val render: (State, Int) -> Unit,
    private val openMicrophone: () -> DictationMicrophone? = { AndroidDictationMicrophone.open(context.applicationContext) },
) {
    private var nextToken = 0L
    private val current = AtomicReference<Recording?>()

    fun begin(active: () -> Boolean, modelId: String = LocalModelCatalog.DICTATION_ID,
        commit: (String) -> CommitTextResult) {
        cancel()
        val installation = LocalModelCatalog.speechModel(modelId)?.release?.id ?: return
        if (!active() || !models.isInstalled(installation)) return
        val token = ++nextToken
        val hold = DictationHold(SystemClock::elapsedRealtime)
        fun deliver(task: LocalModelExecutor.Task, result: Outcome) {
            val accepted = main.post {
                val visible = when (task.stopReason) {
                    LocalModelExecutor.Task.Stop.LOW_MEMORY -> Outcome.Failed(State.LOW_MEMORY)
                    null -> if (result is Outcome.Fatal) Outcome.Failed(State.UNAVAILABLE) else result
                    else -> Outcome.Failed(State.UNAVAILABLE)
                }
                complete(token, visible)
            }
            if (!accepted) discardUndelivered(token)
            (result as? Outcome.Fatal)?.error?.let { throw it }
        }
        val submitted = synchronized(current) {
            val handle = models.worker.submit(installation, 75_000, ::deliver) { task ->
                recognize(token, hold, task, modelId)
            }
            if (handle == null) false else {
                current.set(Recording(token, hold, handle, active, commit))
                true
            }
        }
        if (!submitted) {
            render(State.BUSY, 0)
            return
        }
        render(State.PREPARING, 0)
    }

    fun release() {
        val recording = current.get() ?: return
        if (recording.started == null || !recording.active()) return cancel()
        if (recording.hold.stopped() != null) return
        recording.hold.release()
        main.removeCallbacks(timer)
        recording.waitingForModel = recording.loading()
        render(if (recording.waitingForModel) State.LOADING else State.TRANSCRIBING, 0)
    }

    fun cancel() {
        val recording = current.getAndSet(null) ?: return
        main.removeCallbacks(timer)
        recording.hold.cancel()
        recording.handle.cancel()
        render(State.IDLE, 0)
    }

    private fun recognize(token: Long, hold: DictationHold, task: LocalModelExecutor.Task, selection: String): Outcome {
        return try {
            if (task.cancelled) return Outcome.Failed(State.IDLE)
            if (!models.hasRuntimeMemory()) return Outcome.Failed(State.LOW_MEMORY)
            val lease = models.acquireForRecording(task)
                ?: return Outcome.Failed(State.MODEL_UNAVAILABLE)
            lease.use {
                if (task.cancelled || hold.stopped() != null) return Outcome.Failed(State.IDLE)
                if (!models.hasRuntimeMemory()) return Outcome.Failed(State.LOW_MEMORY)
                if (!checkRecording(token, task, released = false)) return Outcome.Failed(State.IDLE)
                val warmup = DictationWarmup()
                val result = warmup.use {
                    models.watchRuntimeMemory(task).use { captureAndTranscribe(token, hold, task, lease, warmup, selection) }
                }
                // A failed load can race a silent release or the capture deadline. close() has joined it.
                if (warmup.rejected && !task.cancelled && result is Outcome.Failed && result.state != State.LOW_MEMORY) {
                    Outcome.Failed(State.MODEL_UNAVAILABLE)
                } else result
            }
        } catch (_: CancellationException) {
            Outcome.Failed(State.IDLE)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            Outcome.Failed(State.IDLE)
        } catch (_: CompletionException) {
            // The background model loader failed before recognition could begin.
            Outcome.Failed(State.MODEL_UNAVAILABLE)
        } catch (_: Exception) {
            Outcome.Failed(State.UNAVAILABLE)
        } catch (_: LinkageError) {
            Outcome.Failed(State.MODEL_UNAVAILABLE)
        } catch (error: Error) {
            // Let the executor's terminal callback clear the UI state before preserving
            // the process-level failure on its worker thread.
            Outcome.Fatal(error)
        }
    }

    // Only the worker waits. Loading can outlive the permission or editor that authorized capture.
    private fun checkRecording(token: Long, task: LocalModelExecutor.Task, released: Boolean): Boolean {
        val expectedEnd = if (released) DictationHold.End.RELEASED else null
        val check = FutureTask {
            val recording = current.get()
            if (recording?.token != token || recording.hold.stopped() != expectedEnd ||
                task.cancelled || !recording.active()) return@FutureTask false
            if (released && recording.waitingForModel) render(State.TRANSCRIBING, 0)
            true
        }
        if (!main.post(check)) return false
        return try { check.get(1, TimeUnit.SECONDS) } finally {
            check.cancel(false)
            main.removeCallbacks(check)
        }
    }

    private fun captureAndTranscribe(token: Long, hold: DictationHold, task: LocalModelExecutor.Task,
        lease: LocalModelStore.Lease, warmup: DictationWarmup, selection: String): Outcome {
        val capture = DictationCapture(openMicrophone).record(hold, confirmStart = { time ->
            if (!checkRecording(token, task, released = false) || task.cancelled || hold.stopped() != null) {
                return@record false
            }
            warmup.start(lease, task, models, selection)
            val accepted = main.post {
                val recording = current.get()?.takeIf { it.token == token } ?: return@post
                if (task.cancelled || warmup.rejected) return@post
                recording.loading = { warmup.loading }
                recording.started = time
                tick(token)
            }
            if (!accepted) {
                hold.cancel()
                discardUndelivered(token)
                return@record false
            }
            true
        }) { !task.cancelled && !warmup.rejected }
        return when (capture) {
            DictationCaptureResult.Cancelled -> Outcome.Failed(State.IDLE)
            DictationCaptureResult.NoSpeech -> Outcome.Failed(State.NO_SPEECH)
            DictationCaptureResult.TimedOut -> Outcome.Failed(State.TOO_LONG)
            DictationCaptureResult.Unavailable -> Outcome.Failed(State.UNAVAILABLE)
            is DictationCaptureResult.Audio -> capture.use { audio ->
                if (task.cancelled) return Outcome.Failed(State.IDLE)
                if (!models.hasRuntimeMemory()) return Outcome.Failed(State.LOW_MEMORY)
                // Keep cancellation able to wipe PCM during both waits, until the decoder takes over.
                val recognizer = task.registerCancellation { audio.close() }.use {
                    val prepared = warmup.awaitReady() ?: return Outcome.Failed(State.MODEL_UNAVAILABLE)
                    if (task.cancelled) return Outcome.Failed(State.IDLE)
                    if (!models.hasRuntimeMemory()) return Outcome.Failed(State.LOW_MEMORY)
                    if (!checkRecording(token, task, released = true)) return Outcome.Failed(State.IDLE)
                    prepared
                }
                if (task.cancelled) return Outcome.Failed(State.IDLE)
                val text = recognizer.transcribe(audio)
                if (text == null) Outcome.Failed(State.UNAVAILABLE) else Outcome.Transcript(text)
            }
        }
    }

    private fun complete(token: Long, outcome: Outcome) {
        val recording = current.get()?.takeIf { it.token == token } ?: return
        if (!current.compareAndSet(recording, null)) return
        main.removeCallbacks(timer)
        if (!recording.active()) { render(State.IDLE, 0); return }
        when (outcome) {
            is Outcome.Failed -> render(outcome.state, 0)
            is Outcome.Fatal -> render(State.UNAVAILABLE, 0)
            is Outcome.Transcript -> render(State.afterCommit(recording.commit(outcome.text)), 0)
        }
    }

    private fun discardUndelivered(token: Long) {
        // A fast failure can reach this worker path before begin publishes the handle.
        val recording = synchronized(current) {
            val found = current.get()?.takeIf { it.token == token } ?: return
            if (!current.compareAndSet(found, null)) return
            found
        }
        main.removeCallbacks(timer)
        recording.hold.cancel()
        recording.handle.cancel()
    }

    private val timer = Runnable { current.get()?.let { tick(it.token) } }

    private fun tick(token: Long) {
        val recording = current.get()?.takeIf { it.token == token } ?: return
        // The editor or permission can change without a corresponding touch or lifecycle event.
        if (!recording.active()) return cancel()
        if (recording.hold.stopped() != null) return
        val start = recording.started ?: return
        val progress = recordingTick(start, SystemClock.elapsedRealtime()) ?: return
        render(State.RECORDING, progress.seconds)
        if (!main.postDelayed(timer, progress.delayMillis)) cancel()
    }

    private class Recording(val token: Long, val hold: DictationHold, val handle: AiRequestHandle,
        val active: () -> Boolean, val commit: (String) -> CommitTextResult, var started: Long? = null) {
        var loading: () -> Boolean = { false }
        var waitingForModel = false
    }

    private sealed interface Outcome {
        class Transcript(val text: String) : Outcome
        class Failed(val state: State) : Outcome
        class Fatal(val error: Error) : Outcome
    }

    enum class State {
        IDLE, PREPARING, RECORDING, LOADING, TRANSCRIBING, NO_SPEECH, TOO_LONG, BUSY, UNAVAILABLE,
        LOW_MEMORY, MODEL_UNAVAILABLE, COMMIT_REJECTED, COMMIT_UNCERTAIN;

        companion object {
            fun afterCommit(result: CommitTextResult) = when (result) {
                CommitTextResult.ACCEPTED -> IDLE
                CommitTextResult.REJECTED -> COMMIT_REJECTED
                CommitTextResult.UNKNOWN -> COMMIT_UNCERTAIN
            }
        }
    }
}
