package dev.zeroinput.ime.localmodel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LocalModelExecutorTest {
    @Test fun terminalDeliveryReleasesTheSlotButTheNextReaderStillWaitsForDeliveryToReturn() {
        val delivering = CountDownLatch(1)
        val finishDelivery = CountDownLatch(1)
        val next = CountDownLatch(1)
        var outcome: String? = null
        LocalModelExecutor().use { executor ->
            fun deliver(task: LocalModelExecutor.Task, value: String) {
                if (!task.cancelled) outcome = value
                delivering.countDown()
                finishDelivery.await(5, TimeUnit.SECONDS)
            }
            val previous = checkNotNull(executor.submit("speech", 5_000, ::deliver) { "done" })
            try {
                assertTrue(delivering.await(2, TimeUnit.SECONDS))
                assertEquals("done", outcome)
                assertNull(executor.activeModelId())
                assertNotNull(executor.submitText("text", 5_000) { if (!it.cancelled) next.countDown() })
                previous.cancel()
                assertEquals("text", executor.activeModelId())
                assertNull(executor.submitText("third", 5_000) {})
                assertFalse(next.await(30, TimeUnit.MILLISECONDS))
            } finally {
                finishDelivery.countDown()
            }
            assertTrue(next.await(2, TimeUnit.SECONDS))
        }
    }

    @Test fun terminalDeliveryCannotDisplaceTheExplicitRequestAlreadyWaitingForCleanup() {
        val running = CountDownLatch(1)
        val finishCleanup = CountDownLatch(1)
        val replaced = CountDownLatch(1)
        var reserved: String? = null
        var extraAccepted = false
        LocalModelExecutor().use { executor ->
            fun deliver(task: LocalModelExecutor.Task, result: Boolean) {
                if (task.cancelled && result) reserved = executor.activeModelId()
                extraAccepted = executor.submitText("extra", 5_000) {} != null
            }
            val first = checkNotNull(executor.submitText("first", 5_000, ::deliver) {
                running.countDown()
                finishCleanup.await(5, TimeUnit.SECONDS)
            })
            try {
                assertTrue(running.await(2, TimeUnit.SECONDS))
                first.cancel()
                assertNotNull(executor.submitText("reserved", 5_000) { replaced.countDown() })
            } finally {
                finishCleanup.countDown()
            }
            assertTrue(replaced.await(2, TimeUnit.SECONDS))
            assertEquals("reserved", reserved)
            assertFalse(extraAccepted)
        }
    }

    @Test fun speechPressureStopsCaptureWithoutAReaderAndFollowsOnlyTheCurrentCancellationHook() {
        val capture = LocalModelExecutor.Task("speech")
        capture.checkMemory { error("Not recording yet") }
        capture.beginSpeechWatch().use {
            capture.checkMemory { false }
            assertFalse(capture.cancelled)
            capture.checkMemory { true }
            capture.checkMemory { error("Recording already stopped") }
        }
        assertEquals(LocalModelExecutor.Task.Stop.LOW_MEMORY, capture.stopReason)

        val inference = LocalModelExecutor.Task("speech")
        var signalled = 0
        inference.beginSpeechWatch().use {
            val waiting = inference.registerCancellation { error("No longer waiting for model load") }
            var running: AutoCloseable? = null
            inference.checkMemory {
                waiting.close()
                running = inference.registerCancellation { signalled++ }
                true
            }
            running?.close()
            inference.cancel()
        }
        assertEquals(1, signalled)
        assertEquals(LocalModelExecutor.Task.Stop.LOW_MEMORY, inference.stopReason)
    }

    @Test fun aLateSpeechCheckCannotCancelAClosedScopeOrReplaceTheFirstStopReason() {
        val task = LocalModelExecutor.Task("speech")
        val watch = task.beginSpeechWatch()
        task.checkMemory { watch.close(); true }
        assertFalse(task.cancelled)
        task.checkMemory { error("Closed speech scope") }
        task.beginSpeechWatch().use {
            watch.close()
            task.checkMemory { task.cancel(); true }
        }
        assertEquals(LocalModelExecutor.Task.Stop.CANCELLED, task.stopReason)
    }

    @Test fun deadlineSignalsTheReaderOnceAndWinsOverLatePressureAndCancellation() {
        val signal = CountDownLatch(1)
        val finished = CountDownLatch(1)
        var calls = 0
        var reason: LocalModelExecutor.Task.Stop? = null
        LocalModelExecutor().use { executor ->
            assertNotNull(executor.submitText("model", 50) { task ->
                task.registerCancellation { calls++; signal.countDown() }.use {
                    signal.await(2, TimeUnit.SECONDS)
                    task.cancel()
                    task.checkMemory { error("Expired reader") }
                    reason = task.stopReason
                    finished.countDown()
                }
            })
            assertTrue(finished.await(3, TimeUnit.SECONDS))
            assertEquals(1, calls)
            assertEquals(LocalModelExecutor.Task.Stop.TIMEOUT, reason)
        }
    }

    @Test fun pressureStopsOnlyAnActiveTextReaderAndNeverReportsAUserStopAsPressure() {
        val task = LocalModelExecutor.Task("model", text = true)
        task.checkMemory { error("No reader yet") }
        var signals = 0
        task.registerCancellation { signals++ }.use {
            task.checkMemory { false }
            assertFalse(task.cancelled)
            task.checkMemory { true }
            task.checkMemory { error("Already stopped") }
            task.cancel()
        }
        assertTrue(task.cancelled)
        task.expire()
        assertEquals(LocalModelExecutor.Task.Stop.LOW_MEMORY, task.stopReason)
        assertEquals(1, signals)

        val stopped = LocalModelExecutor.Task("model", text = true)
        stopped.registerCancellation { signals++ }.use {
            stopped.checkMemory { stopped.cancel(); true }
        }
        stopped.expire()
        assertEquals(LocalModelExecutor.Task.Stop.CANCELLED, stopped.stopReason)
        assertEquals(2, signals)
    }

    @Test fun latePressureCannotCancelAReplacementOrBlockNativeRelease() {
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val task = LocalModelExecutor.Task("model", text = true)
        val first = task.registerCancellation { error("Closed reader") }
        val checker = java.util.concurrent.FutureTask<Unit> {
            task.checkMemory {
                entered.countDown()
                check(resume.await(5, TimeUnit.SECONDS))
                true
            }
        }
        Thread(checker).start()
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            first.close()
            task.registerCancellation { error("Replacement reader") }.use {
                resume.countDown()
                checker.get(2, TimeUnit.SECONDS)
                assertFalse(task.cancelled)
                assertNull(task.stopReason)
            }
        } finally {
            resume.countDown()
        }
    }

    @Test fun usageStaysVisibleDuringCancellationUntilTheWorkerReleasesItsReader() {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val idle = CountDownLatch(1)
        LocalModelExecutor().use { executor ->
            executor.observeUsage {
                if (executor.activeModelId() == null) idle.countDown() else started.countDown()
            }.use {
                val handle = checkNotNull(executor.submitText("first", 5_000) { finish.await(5, TimeUnit.SECONDS) })
                try {
                    assertTrue(started.await(2, TimeUnit.SECONDS))
                    handle.cancel()
                    assertEquals("first", executor.activeModelId())
                } finally {
                    finish.countDown()
                }
                assertTrue(idle.await(2, TimeUnit.SECONDS))
                assertNull(executor.activeModelId())
            }
        }
    }

    @Test fun cancellationKeepsOtherModelsOutUntilTheNativeReaderCloses() {
        val running = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val closed = CountDownLatch(1)
        LocalModelExecutor().use { executor ->
            val handle = checkNotNull(executor.submit("first", 5_000) { task ->
                task.registerCancellation(cancelled::countDown).use {
                    running.countDown()
                    closed.await(5, TimeUnit.SECONDS)
                }
            })
            try {
                assertTrue(running.await(2, TimeUnit.SECONDS))
                executor.cancel("second")
                assertFalse(cancelled.await(30, TimeUnit.MILLISECONDS))
                handle.cancel()
                assertTrue(cancelled.await(2, TimeUnit.SECONDS))
                assertNull(executor.submit("second", 5_000) {})
            assertNull(executor.submitText("second", 5_000) {})
                closed.countDown()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                var next = executor.submit("second", 5_000) {}
                while (next == null && System.nanoTime() < deadline) {
                    Thread.sleep(10)
                    next = executor.submit("second", 5_000) {}
                }
                assertNotNull(next)
            } finally {
                closed.countDown()
            }
        }
    }

    @Test fun oneNewTextRequestCanWaitForCancelledTextCleanup() {
        val running = CountDownLatch(1)
        val cleanup = CountDownLatch(1)
        val replacement = CountDownLatch(1)
        LocalModelExecutor().use { executor ->
            val first = checkNotNull(executor.submitText("first", 5_000) {
                running.countDown()
                cleanup.await(5, TimeUnit.SECONDS)
            })
            try {
                assertTrue(running.await(2, TimeUnit.SECONDS))
                assertNull(executor.submitText("second", 5_000) {})
                first.cancel()
                assertNull(executor.submit("speech", 5_000) {})
                assertNotNull(executor.submitText("second", 5_000) { if (!it.cancelled) replacement.countDown() })
                assertNull(executor.submitText("third", 5_000) {})
                assertFalse(replacement.await(30, TimeUnit.MILLISECONDS))
                cleanup.countDown()
                assertTrue(replacement.await(2, TimeUnit.SECONDS))
            } finally {
                cleanup.countDown()
            }
        }
    }

    @Test fun modelRemovalCancelsTheWaitingTextRequest() {
        val running = CountDownLatch(1)
        val cleanup = CountDownLatch(1)
        val cancellationSeen = CountDownLatch(1)
        LocalModelExecutor().use { executor ->
            val first = checkNotNull(executor.submitText("first", 5_000) {
                running.countDown()
                cleanup.await(5, TimeUnit.SECONDS)
            })
            try {
                assertTrue(running.await(2, TimeUnit.SECONDS))
                first.cancel()
                assertNotNull(executor.submitText("second", 5_000) { if (it.cancelled) cancellationSeen.countDown() })
                executor.cancel("second")
                cleanup.countDown()
                assertTrue(cancellationSeen.await(2, TimeUnit.SECONDS))
            } finally {
                cleanup.countDown()
            }
        }
    }
}
