package dev.zeroinput.ime.localmodel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LocalModelExecutorTest {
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
}
