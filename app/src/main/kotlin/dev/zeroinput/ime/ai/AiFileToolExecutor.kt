package dev.zeroinput.ime.ai

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import dev.zeroinput.ai.api.*
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/** Revocation is immediate. A provider or its descriptor may block the thread cancelling the signal. */
internal class AiDocumentToolHandle(private val cancellation: Executor) : AiDispatchHandle {
    val signal = CancellationSignal()
    private val cancelled = AtomicBoolean()
    private val writing = AtomicBoolean()
    override val dispatched get() = writing.get()
    fun live() = !cancelled.get()
    fun beforeWrite(current: () -> Boolean): Boolean {
        if (!live() || !writing.compareAndSet(false, true)) return false
        // Recheck the run after publication so concurrent stop cannot miss a possible write.
        return current() && live()
    }
    override fun cancel() {
        if (cancelled.compareAndSet(false, true)) signal.cancelOn(cancellation)
    }
}

internal fun CancellationSignal.cancelOn(worker: Executor) {
    try { worker.execute { runCatching { cancel() } } }
    catch (_: RejectedExecutionException) {
        // The read/write worker retains descriptor ownership and checks revocation independently.
    }
}

/** Only the task's picker-produced URI map is reachable; model arguments never name a URI. */
internal class AiFileToolExecutor(private val resolver: ContentResolver, files: Map<String, Uri>,
    private val worker: Executor, private val cancellation: Executor) : AiToolExecutor {
    companion object {
        // Fixed provider-facing results, independent of the display language.
        const val INVALID_ARGUMENTS = "Invalid file tool arguments."
        const val DOCUMENT_ERROR = "Selected document unavailable or invalid."
    }

    private val files = files.toMap()
    private val definitions = AiFileTools.definitions(files.keys.toList()).associateBy { it.name }
    init { require(files.values.all { it.scheme == ContentResolver.SCHEME_CONTENT }) }

    override fun execute(call: AiToolCall, current: () -> Boolean, completed: (AiToolResult) -> Unit): AiRequestHandle {
        val handle = AiDocumentToolHandle(cancellation)
        val live = { handle.live() && current() }
        try {
            worker.execute work@{
                if (!live()) return@work
                val result = read(call, handle.signal, live)
                if (live()) completed(result)
            }
        } catch (_: RejectedExecutionException) {
            if (live()) completed(AiToolResult(call.id, AiToolResultStatus.FAILED, "Document worker unavailable."))
        }
        return handle
    }

    private fun read(call: AiToolCall, signal: CancellationSignal, live: () -> Boolean): AiToolResult {
        fun invalid() = AiToolResult(call.id, AiToolResultStatus.FAILED, INVALID_ARGUMENTS)
        val args = try {
            require(call.name == AiFileTools.READ || call.name == AiFileTools.SEARCH)
            val schema = AiToolJson.schema(definitions.getValue(call.name).schema)
            AiToolJson.arguments(schema, call.arguments).also {
                if (call.name == AiFileTools.SEARCH) AiFileTools.requireSearchQuery(it.getString("query"))
            }
        } catch (_: Exception) { return invalid() }
        val uri = files[args.getString("file")] ?: return invalid()
        val text = try {
            AiDocumentTextReader.readFile(resolver, uri, signal, live)
        } catch (_: Exception) {
            return AiToolResult(call.id, AiToolResultStatus.FAILED, DOCUMENT_ERROR)
        }
        val content = if (call.name == AiFileTools.READ) {
            val offset = args.getInt("offset")
            if (offset > text.length) return invalid()
            AiFileTools.excerpt(text, offset, args.getInt("length"))
        } else AiFileTools.search(text, args.getString("query"), args.getBoolean("ignore_case"))
        return AiToolResult(call.id, AiToolResultStatus.SUCCESS, content)
    }
}
