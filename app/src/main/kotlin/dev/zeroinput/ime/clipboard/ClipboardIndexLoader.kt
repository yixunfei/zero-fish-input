package dev.zeroinput.ime.clipboard

import android.os.Handler
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.ime.ui.SecureClipboardItemUi
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException

/** Main-thread owner of the keyboard's unauthenticated index presentation. */
internal class ClipboardIndexLoader(
    private val worker: ExecutorService,
    private val handler: Handler,
    private val load: (isCurrent: () -> Boolean) -> List<SecureClipboardItemUi>,
    private val generation: () -> Long = { 0L },
    private val render: (enabled: Boolean, items: List<SecureClipboardItemUi>, failed: Boolean, loading: Boolean) -> Unit,
) {
    @Volatile private var revision = 0L
    private var task: Future<*>? = null
    private var indexGeneration: Long? = null
    // A verified empty index remains a valid snapshot during a same-generation refresh.
    private var snapshot: List<SecureClipboardItemUi>? = null
    private var failed = false

    fun refresh(retry: Boolean, eligible: () -> Boolean) {
        if (!eligible()) { clear(); return }
        val expected = generation()
        // The deletion notification may still be waiting behind this refresh on the main queue.
        if (indexGeneration != null && indexGeneration != expected) {
            snapshot = null
        } else if (retry && !failed) return
        invalidate()
        indexGeneration = expected
        val ticket = revision
        val current = { ticket == revision && expected == generation() }
        fun deliver(result: List<SecureClipboardItemUi>?) {
            if (ticket != revision) return
            val allowed = eligible()
            if (ticket != revision) return
            if (allowed && expected == generation()) publish(result) else clear()
        }
        failed = false
        render(true, snapshot.orEmpty(), false, snapshot == null)
        try {
            task = worker.submit {
                if (!current()) return@submit
                val result = runCatching { load(current) }.getOrNull()
                if (!current()) return@submit
                handler.post { deliver(result) }
            }
        } catch (_: RejectedExecutionException) {
            deliver(null)
        }
    }

    fun clear() {
        invalidate()
        indexGeneration = null
        snapshot = null
        failed = false
        render(false, emptyList(), false, false)
    }

    private fun publish(result: List<SecureClipboardItemUi>?) {
        snapshot = result
        failed = result == null
        render(true, result.orEmpty(), failed, false)
    }

    private fun invalidate() {
        revision++
        task?.cancel(false)
        task = null
        BoundedExecutors.purge(worker)
    }
}
