package dev.zeroinput.ime.management

import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import dev.zeroinput.ime.settings.readBoundedBytesAndClose
import org.junit.Assert.*
import org.junit.Test

class ManagementTaskRunnerTest {
    @Test fun uncooperativeReadsCannotHoldTheManagementQueueOrPublishAfterCancellation() {
        val entered = CountDownLatch(1)
        val closeRequested = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val returned = CountDownLatch(1)
        val input = object : java.io.InputStream() {
            override fun read(): Int {
                entered.countDown()
                while (finish.count != 0L) {
                    try { check(finish.await(5, TimeUnit.SECONDS)) } catch (_: InterruptedException) { }
                }
                returned.countDown()
                return -1
            }
            override fun close() { closeRequested.countDown() }
        }
        val worker = Executors.newSingleThreadExecutor()
        val delivered = java.util.concurrent.atomic.AtomicInteger()
        val runner = ManagementTaskRunner(worker, { it() }, { true }, {}, { delivered.incrementAndGet() })
        try {
            runner.execute({ active -> input.readBoundedBytesAndClose(1, active) }) { delivered.incrementAndGet() }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            runner.close()
            assertTrue(closeRequested.await(3, TimeUnit.SECONDS))
            assertTrue(worker.submit<Boolean> { true }.get(3, TimeUnit.SECONDS))
            assertEquals(1L, returned.count)
            finish.countDown()
            assertTrue(returned.await(3, TimeUnit.SECONDS))
            assertEquals(0, delivered.get())
        } finally {
            finish.countDown()
            runner.close()
            worker.shutdownNow()
        }
    }

    @Test fun cancellationClosesAReadThatIgnoresInterruptionAndReleasesThePageQueue() {
        val reached = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val input = object : java.io.InputStream() {
            override fun read(): Int {
                reached.countDown()
                while (true) {
                    try {
                        check(closed.await(5, TimeUnit.SECONDS))
                        return -1
                    } catch (_: InterruptedException) { /* Only close ends this read. */ }
                }
            }
            override fun close() { closed.countDown() }
        }
        val worker = Executors.newSingleThreadExecutor()
        val callbacks = java.util.concurrent.atomic.AtomicInteger()
        val runner = ManagementTaskRunner(worker, { it() }, { true }, {}, { callbacks.incrementAndGet() })
        try {
            runner.execute({ active -> input.readBoundedBytesAndClose(1024, active) }) { callbacks.incrementAndGet() }
            assertTrue(reached.await(3, TimeUnit.SECONDS))
            runner.cancel()
            assertTrue(closed.await(3, TimeUnit.SECONDS))
            assertTrue(worker.submit<Boolean> { true }.get(3, TimeUnit.SECONDS))
            assertEquals(0, callbacks.get())
        } finally {
            input.close()
            runner.close()
            worker.shutdownNow()
        }
    }

    @Test fun timingOutAnOpenCancelsTheProviderAndClosesItsLateHandleWithoutReading() {
        val cancelled = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val started = CountDownLatch(1)
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val document = ImportDocument(open = {
            started.countDown()
            while (cancelled.count != 0L) {
                try { check(cancelled.await(4, TimeUnit.SECONDS)) } catch (_: InterruptedException) { }
            }
            object : java.io.InputStream() {
                override fun read(): Int { reads.incrementAndGet(); return -1 }
                override fun close() { closed.countDown() }
            }
        }, cancelOpen = { cancelled.countDown() }, timeoutMillis = 500)
        assertThrows(java.util.concurrent.TimeoutException::class.java) {
            document.readBoundedBytesAndClose(1024)
        }
        assertEquals(0L, started.count)
        assertTrue(cancelled.await(3, TimeUnit.SECONDS))
        assertTrue(closed.await(3, TimeUnit.SECONDS))
        assertEquals(0, reads.get())
    }

    @Test fun resultsAndFailuresAreDeliveredOnTheOwnerQueue() {
        val f = Fixture()
        f.runner.execute({ 42 }) { f.values += it }
        f.worker.drain()
        assertTrue(f.values.isEmpty())
        f.deliver()
        assertEquals(listOf(42), f.values)
        f.runner.execute<Int>({ throw IllegalStateException("private fixture") }) { f.values += it }
        f.worker.drain()
        assertTrue(f.failures.isEmpty())
        f.deliver()
        assertEquals(1, f.failures.size)
        assertFalse(f.busy)
    }

    @Test fun rejectedWorkRestoresControlsAndReportsExactlyOnceWithoutRetrying() {
        val f = Fixture()
        f.worker.shutdown()
        var mutations = 0
        f.runner.execute({ mutations++; 1 }) { f.values += it }
        f.deliver()
        assertEquals(0, mutations)
        assertEquals(1, f.failures.size)
        assertFalse(f.busy)
        assertTrue(f.values.isEmpty())
    }

    @Test fun cancellingSuppressesQueuedWorkAndPreviouslyPostedResults() {
        val f = Fixture()
        f.runner.execute({ 1 }) { f.values += it }
        f.worker.drain()
        f.runner.execute({ 2 }) { f.values += it }
        f.runner.cancel()
        f.worker.drain()
        f.deliver()
        assertTrue(f.values.isEmpty())
        assertTrue(f.failures.isEmpty())
        assertFalse(f.busy)
    }

    @Test fun newerRequestCannotBeOverwrittenByAnOlderCompletionOrFailure() {
        val f = Fixture()
        f.runner.execute<Int>({ throw IllegalStateException() }) { f.values += it }
        f.worker.drain()
        f.runner.execute({ 3 }) { f.values += it }
        f.worker.drain()
        f.deliver()
        assertEquals(listOf(3), f.values)
        assertTrue(f.failures.isEmpty())
    }

    @Test fun inactiveOrClosedPageCannotStartOrReceiveWork() {
        val f = Fixture()
        f.active = false
        f.runner.execute({ 1 }) { f.values += it }
        f.active = true
        f.runner.execute({ 2 }) { f.values += it }
        f.worker.drain()
        f.runner.close()
        f.runner.execute({ 3 }) { f.values += it }
        f.deliver()
        assertTrue(f.values.isEmpty())
        assertTrue(f.failures.isEmpty())
    }

    @Test fun cancellationRevokesTheCheckBorrowedByAnInFlightRepositoryWrite() {
        val f = Fixture()
        var current: (() -> Boolean)? = null
        f.runner.execute({ valid -> current = valid; 1 }) { f.values += it }
        f.worker.drain()
        assertTrue(checkNotNull(current).invoke())
        f.runner.cancel()
        assertFalse(checkNotNull(current).invoke())
    }

    @Test fun interruptedWorkerRetainsItsInterruptSignal() {
        val f = Fixture()
        try {
            f.runner.execute<Int>({ throw InterruptedException() }) { f.values += it }
            f.worker.drain()
            assertTrue(Thread.currentThread().isInterrupted)
            f.deliver()
            assertEquals(1, f.failures.size)
            assertFalse(f.busy)
        } finally { Thread.interrupted() }
    }

    @Test fun fatalWorkerErrorStillQueuesBusyStateCleanupBeforeEscaping() {
        val f = Fixture()
        f.runner.execute<Int>({ throw AssertionError("Public worker fixture") }) { f.values += it }
        f.worker.drain()

        assertTrue(f.busy)
        assertEquals(1, f.ui.size)
        f.deliver()

        assertFalse(f.busy)
        assertTrue(f.values.isEmpty())
        assertTrue(f.failures.single() is AssertionError)
    }

    private class Fixture {
        val worker = Queue()
        val ui = ArrayDeque<() -> Unit>()
        var active = true
        var busy = false
        val values = mutableListOf<Int>()
        val failures = mutableListOf<Throwable>()
        val runner = ManagementTaskRunner(worker, { ui += it }, { active }, { busy = it }, { failures += it })
        fun deliver() { while (ui.isNotEmpty()) ui.removeFirst().invoke() }
    }

    private class Queue : AbstractExecutorService() {
        private var stopped = false
        private val pending = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) {
            if (stopped) throw RejectedExecutionException()
            pending += command
        }
        fun drain() { while (pending.isNotEmpty()) pending.removeFirst().run() }
        override fun shutdown() { stopped = true }
        override fun shutdownNow(): MutableList<Runnable> { stopped = true; return pending.toMutableList().also { pending.clear() } }
        override fun isShutdown() = stopped
        override fun isTerminated() = stopped && pending.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = isTerminated
    }
}
