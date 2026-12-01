package dev.zeroinput.ime.ai.program

import dev.zeroinput.program.LocalProgram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class LocalProgramWorkerTest {
    @Test fun stopOrRevocationDoesNotQueueAnotherRunAndReleasesTheSlot() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val current = AtomicBoolean(true)
        val oldPublished = AtomicBoolean()
        val running = LocalProgramWorker.Request()
        try {
            assertTrue(LocalProgramWorker.submit(running, "1", "{}", LocalProgram.Mode.RUN, {
                entered.countDown()
                release.await(2, TimeUnit.SECONDS) && current.get()
            }) { oldPublished.set(true) })
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            current.set(false)
            running.stop()
            assertFalse(LocalProgramWorker.submit(LocalProgramWorker.Request(), "2", "{}", LocalProgram.Mode.RUN, { true }) {})
        } finally {
            release.countDown()
        }

        val outcome = ArrayBlockingQueue<LocalProgram.Outcome>(1)
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        var admitted = false
        while (!admitted && System.nanoTime() - until < 0L) {
            admitted = LocalProgramWorker.submit(LocalProgramWorker.Request(), "2", "{}", LocalProgram.Mode.RUN, { true }) {
                outcome.offer(it)
            }
            if (!admitted) Thread.yield()
        }
        assertTrue(admitted)
        assertEquals(LocalProgram.Outcome.Result("2"), outcome.poll(2, TimeUnit.SECONDS))
        assertFalse(oldPublished.get())
    }
}
