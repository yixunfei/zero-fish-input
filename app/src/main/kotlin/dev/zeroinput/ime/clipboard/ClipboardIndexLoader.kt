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
    private val render: (enabled: Boolean, items: List<SecureClipboardItemUi>, failed: Boolean, loading: Boolean) -> Unit,
) {
    @Volatile private var revision = 0L
    private var task: Future<*>? = null
    private var items = emptyList<SecureClipboardItemUi>()
    private var failed = false

    fun refresh(retry: Boolean, eligible: () -> Boolean) {
        if (!eligible()) { clear(); return }
        if (retry && !failed) return
        invalidate()
        val ticket = revision
        val current = { ticket == revision }
        if (retry) failed = false
        render(true, items, failed, retry)
        try {
            task = worker.submit {
                if (!current()) return@submit
                val result = runCatching { load(current) }.getOrNull()
                if (!current()) return@submit
                handler.post {
                    if (current()) {
                        if (eligible()) publish(result) else clear()
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            publish(null)
        }
    }

    fun clear() {
        invalidate()
        items = emptyList()
        failed = false
        render(false, items, failed, false)
    }

    private fun publish(result: List<SecureClipboardItemUi>?) {
        items = result.orEmpty()
        failed = result == null
        render(true, items, failed, false)
    }

    private fun invalidate() {
        revision++
        task?.cancel(false)
        task = null
        BoundedExecutors.purge(worker)
    }
}
