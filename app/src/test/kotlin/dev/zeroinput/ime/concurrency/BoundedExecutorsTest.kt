package dev.zeroinput.ime.concurrency

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class BoundedExecutorsTest {
    @Test fun takingTheLastTaskDuringCancellationCannotAbortCleanup() {
        // Reproduce a worker taking the only task between a size check and iteration.
        val queue = object : ArrayBlockingQueue<Runnable>(1) {
            var taken: Runnable? = null
            override val size: Int get() = super.size.also { if (it == 1) taken = poll() }
        }
        val executor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.SECONDS, queue)
        try {
            val task = FutureTask { 42 }
            queue.add(task)
            BoundedExecutors.cancelQueued(executor)
            assertTrue(queue.isEmpty())
            if (queue.taken == null) assertTrue(task.isCancelled) else {
                assertSame(task, queue.taken)
                assertFalse(task.isCancelled)
            }
            assertEquals(1, queue.remainingCapacity())
        } finally { executor.shutdownNow() }
    }

    @Test fun cancellationOnlyOwnsMatchingTasksItCanStillRemove() {
        val executor = BoundedExecutors.singleThread("queue-test", 3) as ThreadPoolExecutor
        try {
            val taken = FutureTask { 1 }
            val optional = FutureTask { 2 }
            val control = FutureTask { 3 }
            executor.queue.addAll(listOf(taken, optional, control))
            BoundedExecutors.cancelQueued(executor) { task ->
                if (task === taken) assertSame(taken, executor.queue.poll())
                task !== control
            }
            assertFalse(taken.isCancelled)
            assertTrue(optional.isCancelled)
            assertSame(control, executor.queue.single())
            assertFalse(control.isCancelled)
        } finally { executor.shutdownNow() }
    }
}
