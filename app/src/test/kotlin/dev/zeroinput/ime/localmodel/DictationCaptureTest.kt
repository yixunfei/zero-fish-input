package dev.zeroinput.ime.localmodel

import java.util.concurrent.CompletionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationCaptureTest {
    @Test fun failedReaderStopsAHeldMicrophoneAndDiscardsSilenceOrSpeechWithoutWaitingForRelease() {
        for (throws in listOf(false, true)) for (volume in listOf(0, 800)) {
            val task = LocalModelExecutor.Task("voice")
            val read = CountDownLatch(1)
            val hold = DictationHold { 0 }
            DictationWarmup().use { warmup ->
                val microphone = LabeledPcm(volume.toShort()) { count ->
                    assertEquals(1, count)
                    read.countDown()
                    try {
                        assertEquals(null, warmup.awaitReady())
                        assertFalse(throws)
                    } catch (_: CompletionException) {
                        assertTrue(throws)
                    }
                }
                val result = DictationCapture { microphone }.record(hold, confirmStart = {
                    warmup.load(task) {
                        check(read.await(5, TimeUnit.SECONDS))
                        if (throws) error("Reader failed")
                        null
                    }
                    true
                }) { !task.cancelled && !warmup.rejected }
                assertSame(DictationCaptureResult.Cancelled, result)
                assertEquals(null, hold.stopped())
                assertTrue(warmup.rejected)
                assertFalse(task.cancelled)
                assertTrue(microphone.closed && microphone.buffer.all { it == 0.toShort() })
            }
        }
    }

    @Test fun cancellationAndMemoryPressureDuringLoadingTakePriorityOverAnEmptyReader() {
        for (pressure in listOf(true, false)) {
            val task = LocalModelExecutor.Task("voice")
            task.beginSpeechWatch().use {
                DictationWarmup().use { warmup ->
                    warmup.load(task) {
                        if (pressure) task.checkMemory { true } else task.cancel()
                        null
                    }
                    assertEquals(null, warmup.awaitReady())
                    assertFalse(warmup.rejected)
                    assertEquals(if (pressure) LocalModelExecutor.Task.Stop.LOW_MEMORY
                        else LocalModelExecutor.Task.Stop.CANCELLED, task.stopReason)
                }
            }
        }
    }

    @Test fun `timer follows actual start and skips drift after late callbacks`() {
        val start = 9_000L
        for (elapsed in listOf(0L, 24_999L, 25_000L, 29_999L)) {
            val progress = recordingTick(start, start + elapsed)
            assertEquals((elapsed / 1000).toInt(), progress?.seconds)
            assertEquals(1000 - elapsed % 1000, progress?.delayMillis)
        }
        assertEquals(null, recordingTick(start, start + 30_000))
    }

    @Test fun `full PCM buffer times out even if the clock lags`() {
        val microphone = LabeledPcm(800) {}
        val result = DictationCapture { microphone }.record(DictationHold { 0 }) { true }
        assertSame(DictationCaptureResult.TimedOut, result)
        assertTrue(microphone.closed && microphone.buffer.all { it == 0.toShort() })
    }

    @Test fun `preparation time does not consume the recording allowance`() {
        var now = 0L
        val hold = DictationHold { now }
        now = 2_000L
        var started: Long? = null
        val microphone = LabeledPcm(800) {
            if (it == 2) now = 30_000L
            if (it == 8) hold.release()
        }
        val result = DictationCapture { microphone }.record(hold, {
            started = it
            true
        }) { true }
        assertEquals(2_000L, started)
        (result as DictationCaptureResult.Audio).close()
        assertTrue(microphone.buffer.all { it == 0.toShort() })
    }

    @Test fun `release before the worker starts and revoked consent open no microphone`() {
        val capture = DictationCapture { error("Microphone must remain closed") }
        val hold = DictationHold { 0 }
        assertSame(DictationCaptureResult.Cancelled, capture.record(hold) { false })
        hold.release()
        assertSame(DictationCaptureResult.NoSpeech, capture.record(hold) { true })
    }

    @Test fun `normal release transfers bounded samples after closing the microphone`() {
        assertTrue(AndroidDictationMicrophone.STARTUP_BUFFER_BYTES >= 16_000 * Short.SIZE_BYTES)
        val hold = DictationHold { 0 }
        val microphone = LabeledPcm(800) { if (it == 8) hold.release() }
        val result = DictationCapture { microphone }.record(hold) { true } as DictationCaptureResult.Audio
        assertTrue(microphone.closed)
        assertTrue(microphone.started)
        result.use {
            assertEquals(2240, it.sampleCount)
            assertEquals(800, it.samples.first().toInt())
            assertEquals(0, it.samples[it.sampleCount].toInt())
        }
        assertTrue(microphone.buffer.all { it == 0.toShort() })
    }

    @Test fun `silence clears the PCM and transfers no clip`() {
        val hold = DictationHold { 0 }
        val microphone = LabeledPcm(2) { if (it == 8) hold.release() }
        assertSame(DictationCaptureResult.NoSpeech, DictationCapture { microphone }.record(hold) { true })
        assertTrue(microphone.buffer.all { it == 0.toShort() })
        assertTrue(microphone.closed)
    }

    @Test fun `steady background at different levels clears every sample on normal release`() {
        for (value in listOf(48, 800, -32768)) {
            val hold = DictationHold { 0 }
            val microphone = LabeledPcm(value.toShort()) { if (it == 26) hold.release() }
            assertSame(DictationCaptureResult.NoSpeech, DictationCapture { microphone }.record(hold) { true })
            assertTrue(microphone.closed)
            assertTrue(microphone.buffer.all { it == 0.toShort() })
        }
    }

    @Test fun `steady background check keeps quiet changes in level and short clips intact`() {
        val short = ShortArray(DICTATION_SAMPLE_RATE / 2 - 1) { 60 }
        val quiet = ShortArray(DICTATION_SAMPLE_RATE * 2) { if (it < 800) 90 else 60 }
        for (source in listOf(short, quiet, quiet.reversedArray())) {
            capture(source).use {
                assertEquals(source.size, it.sampleCount)
                assertArrayEquals(source, it.samples.copyOf(it.sampleCount))
            }
        }
    }

    @Test fun `timeout and cancellation during capture clear every sample`() {
        var now = 0L
        val timed = DictationHold { now }
        val timedSource = LabeledPcm(800) { if (it == 8) now = 30_000 }
        assertSame(DictationCaptureResult.TimedOut, DictationCapture { timedSource }.record(timed) { true })
        timed.release()
        assertSame(DictationHold.End.TIMED_OUT, timed.stopped())
        assertTrue(timedSource.buffer.all { it == 0.toShort() })

        val cancelled = DictationHold { now }
        val cancelledSource = LabeledPcm(800) { if (it == 8) { cancelled.cancel(); cancelled.release() } }
        assertSame(DictationCaptureResult.Cancelled, DictationCapture { cancelledSource }.record(cancelled) { true })
        assertTrue(cancelledSource.buffer.all { it == 0.toShort() })
    }

    @Test fun `a release during microphone initialization closes it without starting`() {
        val hold = DictationHold { 0 }
        val microphone = LabeledPcm(800) {}
        val result = DictationCapture { hold.release(); microphone }.record(hold) { true }
        assertSame(DictationCaptureResult.NoSpeech, result)
        assertTrue(microphone.closed)
        assertFalse(microphone.started)
    }

    @Test fun `microphone startup cannot revive an expired preparation or a revoked hold`() {
        var now = 0L
        var allowed = true
        fun checkStart(expected: DictationCaptureResult, stop: (DictationHold) -> Unit) {
            now = 0L
            allowed = true
            val hold = DictationHold { now }
            var closes = 0
            val microphone = object : DictationMicrophone {
                override fun start() = stop(hold)
                override fun read(samples: ShortArray, offset: Int, maximum: Int): Int =
                    throw AssertionError("Unexpected microphone read")
                override fun close() { closes++ }
            }
            val result = DictationCapture { microphone }.record(hold, {
                throw AssertionError("Unexpected recording start")
            }) { allowed }
            assertSame(expected, result)
            assertEquals(1, closes)
        }
        checkStart(DictationCaptureResult.NoSpeech) { it.release() }
        checkStart(DictationCaptureResult.Cancelled) { it.cancel() }
        checkStart(DictationCaptureResult.Cancelled) { allowed = false }
        checkStart(DictationCaptureResult.TimedOut) { now = 30_000L }
    }

    @Test fun `release while closing cannot revive a rejected recording`() {
        val hold = DictationHold { 0 }
        var allowed = true
        val pcm = LabeledPcm(800) { if (it == 8) allowed = false }
        val microphone = object : DictationMicrophone by pcm {
            override fun close() {
                pcm.close()
                hold.release()
                allowed = true
            }
        }
        val result = DictationCapture { microphone }.record(hold) { allowed }
        assertSame(DictationCaptureResult.Cancelled, result)
        assertTrue(pcm.closed)
        assertTrue(pcm.buffer.all { it == 0.toShort() })
    }

    @Test fun `digital padding is trimmed in place without changing faint samples or pauses`() {
        val second = DICTATION_SAMPLE_RATE
        val source = ShortArray(second * 6 + 131)
        source[second + 1] = 1
        source.fill(800, 2 * second, 2 * second + 1_600)
        source[5 * second] = -1
        val expected = source.copyOfRange(second, source.size - second)
        val audio = capture(source)
        audio.use {
            assertEquals(expected.size, it.sampleCount)
            assertArrayEquals(expected, it.samples.copyOf(it.sampleCount))
            assertTrue(it.samples.copyOfRange(it.sampleCount, source.size).all { sample -> sample == 0.toShort() })
        }
        assertTrue(audio.samples.all { it == 0.toShort() })
    }

    @Test fun `subsecond zero edges and the rest of the clip remain intact`() {
        val source = ShortArray(DICTATION_SAMPLE_RATE * 2 + 1_598)
        source.fill(800, DICTATION_SAMPLE_RATE - 1, DICTATION_SAMPLE_RATE + 1_599)
        capture(source).use {
            assertEquals(source.size, it.sampleCount)
            assertArrayEquals(source, it.samples.copyOf(it.sampleCount))
        }
    }

    @Test fun `the shortest audible burst keeps a valid clip at either boundary`() {
        for (start in listOf(0, 48_000)) {
            val source = ShortArray(48_960)
            source.fill(800, start, start + 960)
            capture(source).use {
                assertEquals(1_600, it.sampleCount)
                assertEquals(960, it.samples.count { sample -> sample == 800.toShort() })
            }
        }
    }

    private fun capture(source: ShortArray): DictationCaptureResult.Audio {
        val hold = DictationHold { 0L }
        val microphone = object : DictationMicrophone {
            override fun start() = Unit
            override fun read(samples: ShortArray, offset: Int, maximum: Int): Int {
                val size = minOf(source.size - offset, maximum)
                if (size == 0) hold.release()
                source.copyInto(samples, offset, offset, offset + size)
                return size
            }
            override fun close() = Unit
        }
        return DictationCapture { microphone }.record(hold) { true } as DictationCaptureResult.Audio
    }

    @Test fun `losing the microphone after audible input closes it and discards the entire clip`() {
        for (revoked in listOf(false, true)) {
            val source = object : DictationMicrophone {
                var closed = false
                lateinit var captured: ShortArray
                override fun start() = Unit
                override fun read(samples: ShortArray, offset: Int, maximum: Int): Int {
                    captured = samples
                    if (offset >= 3_200) {
                        if (revoked) throw SecurityException()
                        return -6 // AudioRecord.ERROR_DEAD_OBJECT
                    }
                    samples.fill(800, offset, offset + maximum)
                    return maximum
                }
                override fun close() { closed = true }
            }
            val result = DictationCapture { source }.record(DictationHold { 0 }) { true }
            assertSame(DictationCaptureResult.Unavailable, result)
            assertTrue(source.closed)
            assertTrue(source.captured.all { it == 0.toShort() })
        }
    }

    private class LabeledPcm(private val value: Short, private val afterRead: (Int) -> Unit) : DictationMicrophone {
        private var reads = 0
        var started = false
        var closed = false
        lateinit var buffer: ShortArray

        override fun start() { started = true }

        override fun read(samples: ShortArray, offset: Int, maximum: Int): Int {
            buffer = samples
            samples.fill(value, offset, offset + maximum)
            afterRead(++reads)
            return maximum
        }

        override fun close() { closed = true }
    }
}
