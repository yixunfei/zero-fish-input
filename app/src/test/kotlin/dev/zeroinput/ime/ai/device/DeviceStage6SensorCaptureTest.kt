package dev.zeroinput.ime.ai.device

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceStage6SensorCaptureTest {
    @Test fun listenerSetupFailureAndFailingCloseStillReleaseEarlierResources() {
        val closed = mutableListOf<String>()
        val owner = CameraCaptureResources { it.close() }
        runCatching {
            owner.use {
                it.own(AutoCloseable { closed += "thread" })
                it.own(AutoCloseable { closed += "reader"; error("Close failed") })
                error("Listener registration failed")
            }
        }
        owner.close()
        assertEquals(listOf("reader", "thread"), closed)
    }

    @Test fun delayedOpenAndConfigurationAreReleasedAfterTimeoutWithoutStartingCapture() {
        val releases = ArrayDeque<AutoCloseable>()
        val owner = CameraCaptureResources { releases.addLast(it) }
        var closed = 0
        owner.close()
        repeat(2) { assertEquals(false, owner.own(AutoCloseable { closed++ })) }
        while (releases.isNotEmpty()) releases.removeFirst().close()
        assertEquals(2, closed)
    }

    @Test
    fun closingCaptureClearsPublishedAndLateBytes() {
        val buffer = TransientCaptureBuffer()
        val first = byteArrayOf(1, 2)
        val second = byteArrayOf(3, 4)
        val late = byteArrayOf(5, 6)

        buffer.publish(first)
        buffer.publish(second)
        buffer.close()
        buffer.publish(late)

        assertEquals(listOf(0, 0), first.map(Byte::toInt))
        assertEquals(listOf(0, 0), second.map(Byte::toInt))
        assertEquals(listOf(0, 0), late.map(Byte::toInt))
    }
}
