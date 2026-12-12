package dev.zeroinput.ime.localmodel

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** The gesture runs on the input owner thread. Only the worker gets audio samples. */
internal class DictationHold(private val clock: () -> Long) {
    @Volatile private var deadline = clock() + MAX_RECORDING_MS
    private val end = AtomicReference<End>()
    private val changed = CountDownLatch(1)

    fun recordingStarted(): Long = clock().also { deadline = it + MAX_RECORDING_MS }

    fun release() {
        if (end.compareAndSet(null, if (clock() < deadline) End.RELEASED else End.TIMED_OUT)) changed.countDown()
    }

    fun cancel() {
        end.set(End.CANCELLED)
        changed.countDown()
    }

    fun stopped(): End? = end.get() ?: if (clock() >= deadline) End.TIMED_OUT else null

    fun awaitCapture() {
        changed.await(10, TimeUnit.MILLISECONDS)
    }

    enum class End { RELEASED, CANCELLED, TIMED_OUT }
}

internal interface DictationMicrophone : AutoCloseable {
    fun start()
    fun read(samples: ShortArray, offset: Int, maximum: Int): Int
}

internal sealed interface DictationCaptureResult {
    class Audio(val samples: ShortArray, val sampleCount: Int) : DictationCaptureResult, AutoCloseable {
        override fun close() { samples.fill(0) }
    }
    data object NoSpeech : DictationCaptureResult
    data object Cancelled : DictationCaptureResult
    data object TimedOut : DictationCaptureResult
    data object Unavailable : DictationCaptureResult
}

/** Called on a dedicated worker. Only a normal release transfers ownership of the PCM buffer. */
internal class DictationCapture(private val open: () -> DictationMicrophone?) {
    fun record(hold: DictationHold, started: (Long) -> Unit = {}, allowed: () -> Boolean): DictationCaptureResult {
        if (!allowed()) return DictationCaptureResult.Cancelled
        if (hold.stopped() != null) return resultWithoutAudio(hold)
        val samples = ShortArray(DICTATION_SAMPLE_RATE * (MAX_RECORDING_MS / 1_000).toInt())
        var size = 0
        var transferred = false
        try {
            val microphone = open() ?: return DictationCaptureResult.Unavailable
            microphone.use { source ->
                if (!allowed()) return DictationCaptureResult.Cancelled
                if (hold.stopped() != null) return resultWithoutAudio(hold)
                source.start()
                started(hold.recordingStarted())
                while (size < samples.size && hold.stopped() == null && allowed()) {
                    val wanted = minOf(SAMPLES_PER_READ, samples.size - size)
                    val count = source.read(samples, size, wanted)
                    if (count !in 0..wanted) return DictationCaptureResult.Unavailable
                    if (hold.stopped() != null) {
                        samples.fill(0, size, size + count)
                        break
                    }
                    if (count == 0) hold.awaitCapture()
                    size += count
                }
            }
            if (!allowed()) return DictationCaptureResult.Cancelled
            if (size == samples.size) return DictationCaptureResult.TimedOut
            if (hold.stopped() != DictationHold.End.RELEASED) return resultWithoutAudio(hold)
            if (!hasAudibleSignal(samples, size)) return DictationCaptureResult.NoSpeech
            transferred = true
            return DictationCaptureResult.Audio(samples, size)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return DictationCaptureResult.Cancelled
        } catch (_: SecurityException) {
            return DictationCaptureResult.Unavailable
        } catch (_: IllegalStateException) {
            return DictationCaptureResult.Unavailable
        } finally {
            if (!transferred) samples.fill(0)
        }
    }

    private fun resultWithoutAudio(hold: DictationHold): DictationCaptureResult = when (hold.stopped()) {
        DictationHold.End.TIMED_OUT -> DictationCaptureResult.TimedOut
        DictationHold.End.RELEASED -> DictationCaptureResult.NoSpeech
        else -> DictationCaptureResult.Cancelled
    }

    private fun hasAudibleSignal(samples: ShortArray, count: Int): Boolean {
        if (count < DICTATION_SAMPLE_RATE / 10) return false
        // SenseVoice produces tokens on digital silence. Require sustained nonzero energy
        // before offering the clip to the recognizer. This is a silence gate.
        val window = DICTATION_SAMPLE_RATE / 100
        var audibleWindows = 0
        for (start in 0..count - window step window) {
            var energy = 0L
            for (index in start until start + window) {
                val value = samples[index].toInt()
                energy += value * value
            }
            if (energy >= window * MIN_RMS * MIN_RMS && ++audibleWindows >= 6) return true
        }
        return false
    }

    private companion object {
        const val SAMPLES_PER_READ = 320
        const val MIN_RMS = 48L
    }
}

internal const val DICTATION_SAMPLE_RATE = 16_000
private const val MAX_RECORDING_MS = 30_000L
