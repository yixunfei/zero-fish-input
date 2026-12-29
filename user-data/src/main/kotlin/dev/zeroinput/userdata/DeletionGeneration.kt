package dev.zeroinput.userdata

import java.util.concurrent.atomic.AtomicReference

/** A clear revokes existing operations before waiting for storage and retires requests made during it. */
internal class DeletionGeneration {
    private data class State(val version: Long = 0, val clearing: Int = 0, val failed: Boolean = false) {
        val blocked get() = clearing != 0 || failed
    }

    private val state = AtomicReference(State())

    fun get(): Long = state.get().version
    val blocked: Boolean get() = state.get().blocked

    /** Single-entry removal already owns the storage lock, but must not race a whole-store clear. */
    fun advance(expected: Long): Boolean {
        val current = state.get()
        return !current.blocked && current.version == expected &&
            state.compareAndSet(current, current.copy(version = expected + 1))
    }

    fun clear(lock: Any, onChange: () -> Unit = {}, delete: () -> Unit) {
        state.updateAndGet { it.copy(version = it.version + 1, clearing = it.clearing + 1) }
        onChange()
        try {
            synchronized(lock) {
                var success = false
                try {
                    delete()
                    success = true
                } finally {
                    // Concurrent requests need not acquire the lock in request order. Only the
                    // last completion can reopen the store, and only if it actually succeeded.
                    state.updateAndGet { State(it.version + 1, it.clearing - 1, failed = !success) }
                }
            }
        } finally {
            onChange()
        }
    }
}
