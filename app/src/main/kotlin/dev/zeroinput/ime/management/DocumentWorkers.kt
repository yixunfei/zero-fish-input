package dev.zeroinput.ime.management

import java.io.Closeable
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** A provider can ignore interrupts during open, I/O and close. Only the page worker waits for it. */
internal class DocumentWorkers(name: String) {
    private val slots = Semaphore(2)
    private val io = pool(name)
    private val cleanup = pool("$name-cancel")
    private fun pool(name: String) = ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS,
        ArrayBlockingQueue(2), { work -> Thread(work, name).apply { priority = Thread.NORM_PRIORITY - 1 } })
        .apply { allowCoreThreadTimeOut(true) }

    fun <H : Closeable, T : Any> transfer(
        open: () -> H,
        cancelOpen: () -> Unit,
        timeoutMillis: Long,
        current: () -> Boolean,
        discard: (T) -> Unit = {},
        operation: (H, checkActive: () -> Unit) -> T,
    ): T {
        if (!slots.tryAcquire()) throw RejectedExecutionException()
        val handle = AtomicReference<H?>()
        val revoked = AtomicBoolean()
        val value = AtomicReference<T?>()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        fun checkActive() {
            if (revoked.get() || !current()) throw CancellationException()
            if (deadline - System.nanoTime() <= 0L) throw TimeoutException()
        }
        val task = try {
            io.submit {
                try {
                    checkActive()
                    val opened = open()
                    handle.set(opened)
                    checkActive()
                    value.set(operation(opened, ::checkActive))
                } finally {
                    try { handle.getAndSet(null)?.close() }
                    finally { if (revoked.get()) value.getAndSet(null)?.let(discard) }
                }
            }
        } catch (error: RejectedExecutionException) {
            slots.release()
            throw error
        }
        try {
            task.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
            checkActive()
            return checkNotNull(value.getAndSet(null))
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        } finally {
            revoked.set(true)
            value.getAndSet(null)?.let(discard)
            if (task.cancel(true)) {
                io.purge()
                // Reserve capacity until cleanup returns, even if the provider ignores cancellation.
                cleanup.execute {
                    try {
                        val opened = handle.getAndSet(null)
                        if (opened == null) cancelOpen() else opened.close()
                    } catch (_: Exception) {
                        // Already revoked. Never repeat a provider call.
                    } finally { slots.release() }
                }
            } else slots.release()
        }
    }
}
