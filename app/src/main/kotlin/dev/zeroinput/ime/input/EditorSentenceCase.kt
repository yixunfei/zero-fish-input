package dev.zeroinput.ime.input

import android.os.Handler
import android.text.InputType
import android.text.TextUtils
import android.view.inputmethod.InputConnection
import dev.zeroinput.ime.concurrency.BoundedExecutors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicLong

/** Only the latest editor hint matters. A slow editor must never block a key event. */
internal class EditorSentenceCase {
    private val worker = BoundedExecutors.singleThread("zeroinput-caps", 1, idleTimeoutMillis = 5000)
    private val generation = AtomicLong()
    private var pending: Future<*>? = null

    fun query(connection: InputConnection, main: Handler, apply: (Boolean) -> Unit) {
        val request = generation.get()
        try {
            pending = worker.submit {
                if (generation.get() != request) return@submit
                val mode = try {
                    connection.getCursorCapsMode(TextUtils.CAP_MODE_SENTENCES)
                } catch (_: RuntimeException) { 0 }
                main.post { if (generation.get() == request) apply(mode and TextUtils.CAP_MODE_SENTENCES != 0) }
            }
        } catch (_: RejectedExecutionException) { apply(false) }
    }

    fun cancel() {
        generation.incrementAndGet()
        pending?.cancel(false)
        pending = null
        BoundedExecutors.purge(worker)
    }

    fun close() {
        cancel()
        worker.shutdownNow()
    }

    companion object {
        fun supported(type: Int): Boolean = type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            when (type and InputType.TYPE_MASK_VARIATION) {
                InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
                InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT -> true
                else -> false
            }
    }
}
