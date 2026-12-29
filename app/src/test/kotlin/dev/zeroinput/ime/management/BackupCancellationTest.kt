package dev.zeroinput.ime.management

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class BackupCancellationTest {
    @Test fun timedOutOpenCancelsOffThePageWorkerAndNeverWritesTheLateDescriptor() {
        val opened = CountDownLatch(1)
        val cancelRequested = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val writes = AtomicInteger()
        val bytes = byteArrayOf(1, 2)
        val document = NewBackupDocument(open = {
            opened.countDown()
            ignoreInterruptsUntil(release)
            object : Target() {
                override fun openEmpty(): OutputStream {
                    writes.incrementAndGet()
                    return super.openEmpty()
                }
                override fun close() = closed.countDown()
            }
        }, cancelOpen = {
            cancelRequested.countDown()
            ignoreInterruptsUntil(release)
        }, timeoutMillis = 500)
        try {
            assertThrows(TimeoutException::class.java) { document.write(bytes) { true } }
            assertEquals(0L, opened.count)
            assertTrue(cancelRequested.await(3, TimeUnit.SECONDS))
            assertTrue(bytes.all { it == 0.toByte() })
        } finally { release.countDown() }
        assertTrue(closed.await(3, TimeUnit.SECONDS))
        assertEquals(0, writes.get())
    }

    @Test fun cancelledWriteAndBlockingCloseCannotHoldThePageQueueOrPublishLateSuccess() {
        val started = CountDownLatch(1)
        val closing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        val callbacks = AtomicInteger()
        val bytes = byteArrayOf(1, 2)
        val document = NewBackupDocument(open = {
            object : Target() {
                override fun openEmpty() = object : ByteArrayOutputStream() {
                    override fun write(buffer: ByteArray, offset: Int, length: Int) {
                        started.countDown()
                        ignoreInterruptsUntil(release)
                        super.write(buffer, offset, length)
                    }
                    override fun close() { finished.countDown() }
                }
                override fun close() {
                    closing.countDown()
                    ignoreInterruptsUntil(release)
                }
            }
        })
        val runner = ManagementTaskRunner(worker, { it() }, { true }, {}, { callbacks.incrementAndGet() })
        try {
            runner.execute({ current -> document.write(bytes, current) }) { callbacks.incrementAndGet() }
            assertTrue(started.await(3, TimeUnit.SECONDS))
            runner.cancel()
            assertTrue(closing.await(3, TimeUnit.SECONDS))
            val refreshed = CountDownLatch(1)
            runner.execute({ true }) { refreshed.countDown() }
            assertTrue(refreshed.await(3, TimeUnit.SECONDS))
            assertEquals(1L, finished.count)
            assertArrayEquals(byteArrayOf(1, 2), bytes)
            release.countDown()
            assertTrue(finished.await(3, TimeUnit.SECONDS))
            assertTrue(bytes.all { it == 0.toByte() })
            assertEquals(0, callbacks.get())
        } finally {
            release.countDown()
            runner.close()
            worker.shutdownNow()
        }
    }

    @Test fun timeoutWhileClosingAfterWriteIsUncertainAndCannotReplay() {
        val closes = AtomicInteger()
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val calls = AtomicInteger()
        val bytes = byteArrayOf(1, 2)
        val document = NewBackupDocument(open = {
            calls.incrementAndGet()
            object : Target() {
                override fun close() {
                    closes.incrementAndGet()
                    ignoreInterruptsUntil(release)
                    closed.countDown()
                }
            }
        }, timeoutMillis = 500)
        try {
            assertThrows(UncertainBackupWrite::class.java) { document.write(bytes) { true } }
            assertTrue(bytes.all { it == 0.toByte() })
            assertEquals(1, closes.get())
        } finally { release.countDown() }
        assertTrue(closed.await(3, TimeUnit.SECONDS))
        val retry = byteArrayOf(3)
        assertThrows(IllegalStateException::class.java) { document.write(retry) { true } }
        assertTrue(retry.all { it == 0.toByte() })
        assertEquals(1, calls.get())
    }

    private open class Target : BackupTarget {
        override fun openEmpty(): OutputStream = ByteArrayOutputStream()
        override fun verifySize(size: Int) = Unit
        override fun close() = Unit
    }

    private fun ignoreInterruptsUntil(gate: CountDownLatch) {
        while (gate.count != 0L) {
            try { check(gate.await(6, TimeUnit.SECONDS)) } catch (_: InterruptedException) { }
        }
    }
}
