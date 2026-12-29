package dev.zeroinput.ime.localmodel

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** The gesture runs on the input owner thread. Only the worker gets audio samples. */
internal class DictationHold(private val clock: () -> Long) {
    @Volatile private var deadline = clock() + MAX_RECORDING_MS
    private val end = AtomicReference<End>()
    private val changed = CountDownLatch(1)

    fun recordingStarted(): Long? {
        val now = clock()
        if (now >= deadline || end.get() != null) return null
        deadline = now + MAX_RECORDING_MS
        return now
    }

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
    fun record(hold: DictationHold, confirmStart: (Long) -> Boolean = { true },
        allowed: () -> Boolean): DictationCaptureResult {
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
                // Platform startup can outlive the gesture, its authorization or the preparation deadline.
                if (!allowed()) return DictationCaptureResult.Cancelled
                val start = hold.recordingStarted() ?: return resultWithoutAudio(hold)
                if (!confirmStart(start)) return DictationCaptureResult.Cancelled
                while (size < samples.size && hold.stopped() == null) {
                    if (!allowed()) return DictationCaptureResult.Cancelled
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
            val retained = prepareClip(samples, size) ?: return DictationCaptureResult.NoSpeech
            if (!allowed() || hold.stopped() != DictationHold.End.RELEASED) return DictationCaptureResult.Cancelled
            transferred = true
            return DictationCaptureResult.Audio(samples, retained)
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
        if (count < MIN_CLIP) return false
        // SenseVoice produces tokens on digital silence. Require sustained nonzero energy
        // before offering the clip to the recognizer. This is a silence gate.
        val window = FRAME_SHIFT
        var audibleWindows = 0
        for (start in 0..count - window step window) {
            val energy = windowEnergy(samples, start, window)
            if (energy >= window * MIN_RMS * MIN_RMS && ++audibleWindows >= 6) return true
        }
        return false
    }

    private fun windowEnergy(samples: ShortArray, start: Int, window: Int): Long {
        var energy = 0L
        for (index in start until start + window) {
            val value = samples[index].toInt()
            energy += value * value
        }
        return energy
    }

    // The model can label a continuous hum or hiss as speech and emit a word.
    // Only suppress long clips whose full 20 ms windows stay within about 3 dB.
    // Keep short utterances and changes in level, regardless of absolute volume.
    private fun isSteadyBackground(samples: ShortArray, first: Int, end: Int): Boolean {
        if (end - first < DICTATION_SAMPLE_RATE / 2) return false
        val window = 2 * FRAME_SHIFT
        var lowest = Long.MAX_VALUE
        var highest = 0L
        for (start in first..end - window step window) {
            val energy = windowEnergy(samples, start, window)
            lowest = minOf(lowest, energy)
            highest = maxOf(highest, energy)
            if (highest > 2 * lowest) return false
        }
        return true
    }

    // Long zero tails distort SenseVoice output. Never remove quiet speech or an internal pause.
    // Preserve the 10 ms filterbank grid so trimming never shifts the analysis windows.
    private fun prepareClip(samples: ShortArray, count: Int): Int? {
        if (!hasAudibleSignal(samples, count)) return null
        var first = 0
        while (first < count && samples[first] == 0.toShort()) first++
        var end = count
        while (end > first && samples[end - 1] == 0.toShort()) end--
        if (isSteadyBackground(samples, first, end)) return null
        fun trim(zeros: Int, available: Int): Int {
            if (zeros < DICTATION_SAMPLE_RATE) return 0
            return minOf(zeros, available) / FRAME_SHIFT * FRAME_SHIFT
        }
        val start = trim(first, count - MIN_CLIP)
        val limit = count - trim(count - end, count - start - MIN_CLIP)
        val retained = limit - start
        if (start > 0) {
            samples.copyInto(samples, 0, start, limit)
            samples.fill(0, retained, count)
        }
        return retained
    }

    private companion object {
        const val SAMPLES_PER_READ = 320
        const val MIN_RMS = 48L
        const val MIN_CLIP = DICTATION_SAMPLE_RATE / 10
        const val FRAME_SHIFT = DICTATION_SAMPLE_RATE / 100
    }
}

internal data class RecordingTick(val seconds: Int, val delayMillis: Long)

internal fun recordingTick(start: Long, now: Long): RecordingTick? {
    val elapsed = (now - start).coerceAtLeast(0L)
    if (elapsed >= MAX_RECORDING_MS) return null
    return RecordingTick((elapsed / 1_000).toInt(), 1_000 - elapsed % 1_000)
}

internal const val DICTATION_SAMPLE_RATE = 16_000
private const val MAX_RECORDING_MS = 30_000L
