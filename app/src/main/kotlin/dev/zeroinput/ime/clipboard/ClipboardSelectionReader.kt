package dev.zeroinput.ime.clipboard

import android.os.SystemClock
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.ime.textstego.StegoPastePolicy
import dev.zeroinput.ime.ui.StegoField
import dev.zeroinput.userdata.SecureClipboardVault
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException

/** Main-thread owner with one bounded, cancellable read through Android's editor proxy. */
internal class ClipboardSelectionReader(
    private val post: (() -> Unit) -> Unit,
    private val worker: ExecutorService = BoundedExecutors.singleThread("zeroinput-copy-selection", 1),
    private val now: () -> Long = SystemClock::elapsedRealtime,
) : AutoCloseable {
    private var pending: Read? = null

    fun read(length: Int, selectedText: () -> CharSequence?, isCurrent: () -> Boolean,
             naturalWording: Boolean = false, result: (ClipboardImportRequest?) -> Unit) {
        cancel()
        if (length !in 1..SecureClipboardVault.MAX_VALUE_LENGTH || !isCurrent()) {
            result(null)
            return
        }
        val request = Read()
        pending = request
        try {
            request.task = worker.submit {
                // The main owner revokes this lease on editor, selection and interaction changes.
                // Only the delivery callback consults the main-thread editor and view state.
                if (request.cancelled) return@submit
                val value = try {
                    selectedText()?.takeIf { it.length == length }?.let { value ->
                        if (naturalWording) parseWordingSelection(value) else ClipboardImportText.parse(value, now = now)
                    }
                } catch (_: RuntimeException) { null }
                request.offer(value)
                post {
                    if (pending === request) {
                        pending = null
                        val draft = request.take()
                        if (isCurrent()) result(draft) else draft?.close()
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            cancel()
            result(null)
        }
    }

    private fun parseWordingSelection(value: CharSequence): ClipboardImportRequest? {
        if (value.isBlank() || !StegoPastePolicy.accepts(StegoField.CARRIER, value)) return null
        return ClipboardImportRequest(CharArray(value.length) { value[it] }, allowsStegoImport = true, now = now)
    }

    fun cancel() {
        pending?.close()
        pending = null
        BoundedExecutors.purge(worker)
    }

    override fun close() { cancel(); worker.shutdownNow() }

    private class Read : AutoCloseable {
        @Volatile var cancelled = false
        var task: Future<*>? = null
        private var draft: ClipboardImportRequest? = null

        @Synchronized fun offer(value: ClipboardImportRequest?) {
            if (cancelled) value?.close() else draft = value
        }
        @Synchronized fun take(): ClipboardImportRequest? = draft.also { draft = null }
        @Synchronized override fun close() {
            cancelled = true
            task?.cancel(true)
            draft?.close()
            draft = null
        }
    }
}
