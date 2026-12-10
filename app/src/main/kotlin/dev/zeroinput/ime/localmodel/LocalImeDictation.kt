package dev.zeroinput.ime.localmodel

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import dev.zeroinput.ai.api.AiRequestHandle
import java.util.concurrent.CancellationException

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
        val start = SystemClock.elapsedRealtime()
        val token = ++nextToken
        val hold = DictationHold(SystemClock::elapsedRealtime)
        val handle = models.worker.submit(LocalModelCatalog.DICTATION_ID, 75_000) { task ->
            val result = recognize(hold, task) { main.post { if (current?.token == token) render(State.TRANSCRIBING, 0) } }
            main.post { complete(token, if (task.cancelled) Outcome.Failed(State.IDLE) else result) }
        }
        if (handle == null) {
            render(State.BUSY, 0)
            return
        }
        current = Recording(token, start, hold, handle, active, commit)
        tick(token)
    }

    fun release() { current?.hold?.release(); main.removeCallbacks(timer) }

    fun cancel() {
        val recording = current ?: return
        current = null
        main.removeCallbacks(timer)
        recording.hold.cancel()
        recording.handle.cancel()
        render(State.IDLE, 0)
    }

    private fun recognize(hold: DictationHold, task: LocalModelExecutor.Task, transcribing: () -> Unit): Outcome {
        if (task.cancelled) return Outcome.Failed(State.IDLE)
        if (!models.hasRuntimeMemory()) return Outcome.Failed(State.LOW_MEMORY)
        val capture = DictationCapture(openMicrophone).record(hold) { !task.cancelled }
        return when (capture) {
            DictationCaptureResult.Cancelled -> Outcome.Failed(State.IDLE)
            DictationCaptureResult.NoSpeech -> Outcome.Failed(State.NO_SPEECH)
            DictationCaptureResult.TimedOut -> Outcome.Failed(State.TOO_LONG)
            DictationCaptureResult.Unavailable -> Outcome.Failed(State.UNAVAILABLE)
            is DictationCaptureResult.Audio -> capture.use { audio ->
                if (task.cancelled) return Outcome.Failed(State.IDLE)
                transcribing()
                runRecognition(audio, task)
            }
        }
    }

    private fun runRecognition(audio: DictationCaptureResult.Audio, task: LocalModelExecutor.Task): Outcome = try {
        val lease = models.store.acquire(LocalModelCatalog.DICTATION_ID) { task.cancelled }
        lease?.use {
            when {
                task.cancelled -> Outcome.Failed(State.IDLE)
                !models.hasRuntimeMemory() -> Outcome.Failed(State.LOW_MEMORY)
                else -> {
                    val text = SenseVoiceRuntime().transcribe(it.files, audio, task)
                    if (text == null) Outcome.Failed(State.UNAVAILABLE) else Outcome.Transcript(text)
                }
            }
        } ?: Outcome.Failed(State.UNAVAILABLE)
    } catch (_: CancellationException) {
        Outcome.Failed(State.IDLE)
    } catch (_: Exception) {
        Outcome.Failed(State.UNAVAILABLE)
    } catch (_: LinkageError) {
        Outcome.Failed(State.UNAVAILABLE)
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
        val seconds = ((SystemClock.elapsedRealtime() - recording.started) / 1_000).toInt().coerceIn(0, 30)
        render(State.RECORDING, seconds)
        main.postDelayed(timer, 1_000)
    }

    private data class Recording(val token: Long, val started: Long, val hold: DictationHold,
        val handle: AiRequestHandle, val active: () -> Boolean, val commit: (String) -> Boolean)

    private sealed interface Outcome {
        class Transcript(val text: String) : Outcome
        class Failed(val state: State) : Outcome
    }

    enum class State { IDLE, RECORDING, TRANSCRIBING, NO_SPEECH, TOO_LONG, BUSY, UNAVAILABLE, LOW_MEMORY }
}
