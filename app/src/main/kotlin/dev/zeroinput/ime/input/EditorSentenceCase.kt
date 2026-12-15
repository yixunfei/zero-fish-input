package dev.zeroinput.ime.input

import android.os.Handler
import android.text.InputType
import android.text.TextUtils
import android.view.inputmethod.InputConnection
import dev.zeroinput.ime.concurrency.BoundedExecutors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException

/** Only the latest editor hint matters. A slow editor must never block a key event. */
internal class EditorSentenceCase {
    private val worker = BoundedExecutors.singleThread("zeroinput-caps", 1, idleTimeoutMillis = 5000)
    private var pending: Hint? = null
    private var closed = false

    fun query(connection: InputConnection, main: Handler, apply: (Boolean) -> Unit) {
        if (closed) return
        cancel()
        val hint = Hint(main, apply)
        pending = hint
        try {
            hint.task = worker.submit { hint.read(connection) }
        } catch (_: RejectedExecutionException) {
            pending = null
            apply(false)
        }
    }

    fun cancel() {
        val hint = pending ?: return
        pending = null
        hint.cancel()
        BoundedExecutors.purge(worker)
    }

    fun close() {
        closed = true
        cancel()
        worker.shutdownNow()
    }

    // Detach the view and session even if the editor ignores interruption.
    private class Hint(private val main: Handler, @Volatile private var deliver: ((Boolean) -> Unit)?) : Runnable {
        var task: Future<*>? = null
        private var uppercase = false

        fun read(connection: InputConnection) {
            if (deliver == null) return
            val mode = try {
                connection.getCursorCapsMode(TextUtils.CAP_MODE_SENTENCES)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            } catch (_: RuntimeException) { 0 }
            if (deliver == null) return
            uppercase = mode and TextUtils.CAP_MODE_SENTENCES != 0
            if (!main.post(this)) deliver = null
            // Cancellation may have removed callbacks just before the post.
            if (deliver == null) main.removeCallbacks(this)
        }

        override fun run() {
            val callback = deliver ?: return
            deliver = null
            callback(uppercase)
        }

        fun cancel() {
            deliver = null
            task?.cancel(true)
            main.removeCallbacks(this)
        }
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
