package dev.zeroinput.ime.ai.device

import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * Thread-safe cancellation fan-out for a single Stage 6 operation.
 *
 * The platform adapter registers a resource-closing callback (for example a
 * ContentResolver CancellationSignal), so a blocking provider read can be
 * interrupted by providers that honor Android's cancellation protocol. Android
 * writes have no equivalent cancellation API: invalidation suppresses delivery
 * and later steps, but cannot roll back a write already dispatched to a provider.
 */
internal class DeviceStage6Cancellation(private val cancellationExecutor: Executor) {
    private val lock = Any()
    private val listeners = mutableListOf<() -> Unit>()
    private val wakeups = mutableListOf<() -> Unit>()
    @Volatile private var cancelled = false

    val isCancelled: Boolean get() = cancelled

    fun register(listener: () -> Unit) = add(listeners, listener)

    /** Only for local sensor wakeups and in-memory erasure, never Binder or descriptor operations. */
    fun registerWakeup(listener: () -> Unit) = add(wakeups, listener)

    private fun add(collection: MutableList<() -> Unit>, listener: () -> Unit): AutoCloseable {
        synchronized(lock) {
            if (!cancelled) {
                collection += listener
                return AutoCloseable { synchronized(lock) { collection.remove(listener) } }
            }
        }
        if (collection === wakeups) runCatching(listener) else dispatch(listOf(listener))
        return AutoCloseable {}
    }

    fun cancel() {
        val (local, provider) = synchronized(lock) {
            if (cancelled) return
            cancelled = true
            val pending = wakeups.toList() to listeners.toList()
            wakeups.clear()
            listeners.clear()
            pending
        }
        local.forEach { runCatching(it) }
        dispatch(provider)
    }

    /** A camera handle delivered after its capture worker exited has no other cleanup owner. */
    fun releaseLateCamera(resource: AutoCloseable) {
        try {
            cancellationExecutor.execute { runCatching { resource.close() } }
        } catch (_: RejectedExecutionException) {
            runCatching { resource.close() }
        }
    }

    private fun dispatch(callbacks: List<() -> Unit>) {
        if (callbacks.isEmpty()) return
        try {
            cancellationExecutor.execute { callbacks.forEach { runCatching(it) } }
        } catch (_: RejectedExecutionException) {
            // Keep revocation synchronous. The operation worker owns final cleanup when the provider returns.
        }
    }
}
