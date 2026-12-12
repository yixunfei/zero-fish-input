package dev.zeroinput.ime.localmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationCaptureTest {
    @Test fun `preparation time does not consume the recording allowance`() {
        var now = 0L
        val hold = DictationHold { now }
        now = 2_000L
        var started: Long? = null
        val microphone = LabeledPcm(800) {
            if (it == 2) now = 30_000L
            if (it == 8) hold.release()
        }
        val result = DictationCapture { microphone }.record(hold, { started = it }) { true }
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
