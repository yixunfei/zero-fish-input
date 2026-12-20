package dev.zeroinput.ime.handwriting

import android.os.Handler
import android.os.Looper
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.model.OfflineHandwritingRecognizer
import dev.zeroinput.model.HandwritingResourceUnavailableException
import java.util.concurrent.CancellationException
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal interface HandwritingRecognizer : AutoCloseable {
    fun recognize(strokes: List<FloatArray>, cancelled: () -> Boolean): List<String>
}

internal class OnnxHandwritingRecognizer(private val delegate: OfflineHandwritingRecognizer) : HandwritingRecognizer {
    override fun recognize(strokes: List<FloatArray>, cancelled: () -> Boolean): List<String> =
        delegate.recognize(strokes, cancelled)
    override fun close() = delegate.close()
}

internal sealed interface HandwritingResult {
    data class Candidates(val values: List<String>) : HandwritingResult
    data object ResourceUnavailable : HandwritingResult
    data object Retry : HandwritingResult
}

/** Owns each copied stroke buffer until it is cancelled or the worker finishes. */
internal class HandwritingRequest(private val strokes: List<FloatArray>) {
    private val state = AtomicInteger(0) // 0 queued, 1 running, 2 wiped

    fun run(block: (List<FloatArray>) -> Unit) {
        if (!state.compareAndSet(0, 1)) return
        try { block(strokes) } finally { wipe() }
    }

    fun cancelQueued() {
        if (state.compareAndSet(0, 2)) strokes.forEach { it.fill(0f) }
    }

    private fun wipe() {
        strokes.forEach { it.fill(0f) }
        state.set(2)
    }

    companion object {
        fun copyOf(strokes: List<FloatArray>): HandwritingRequest? {
            if (strokes.size !in 1..48 || strokes.any { stroke ->
                stroke.size !in 2..1024 || stroke.size % 2 != 0 ||
                    stroke.any { !it.isFinite() }
            }) return null
            return HandwritingRequest(strokes.map { stroke ->
                stroke.clone().also { copy ->
                    for (index in copy.indices) copy[index] = copy[index].coerceIn(0f, 1f)
                }
            })
        }
    }
}

/** Main-thread owner of debouncing, one worker, and replaceable session-only results. */
internal class HandwritingCoordinator(
    private val handler: Handler,
    private val createRecognizer: () -> HandwritingRecognizer,
    private val deliver: (HandwritingResult) -> Unit,
    private val resourceRevision: () -> Long = { 0L },
    private val postMain: (Runnable) -> Boolean = handler::post,
) : AutoCloseable {
    private val worker = BoundedExecutors.singleThread("zeroinput-handwriting", queueCapacity = 1)
    private val generation = AtomicLong()
    private var pending: Runnable? = null
    private var pendingRequest: HandwritingRequest? = null
    private var task: Future<*>? = null
    private var taskRequest: HandwritingRequest? = null
    private var recognizer: HandwritingRecognizer? = null
    private var preparedResourceRevision = -1L
    private val deliveryLock = Any()
    private var delivery: Runnable? = null
    @Volatile private var closed = false

    fun checkResources(available: () -> Boolean) {
        invalidate()
        if (closed) return
        val ticket = generation.get()
        val resourceTicket = resourceRevision()
        try {
            task = worker.submit {
                if (isCurrent(ticket) && runCatching(available).getOrNull() == false) {
                    postResult(ticket) {
                        if (resourceRevision() == resourceTicket) deliver(HandwritingResult.ResourceUnavailable)
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            // A stroke request can still start recognition once the worker is available.
        }
    }

    fun request(strokes: List<FloatArray>) {
        check(Looper.myLooper() == handler.looper)
        invalidate()
        if (closed || strokes.isEmpty()) return
        val request = HandwritingRequest.copyOf(strokes) ?: run {
            deliver(HandwritingResult.Candidates(emptyList()))
            return
        }
        val ticket = generation.get()
        val resourceTicket = resourceRevision()
        val runnable = Runnable {
            pending = null
            pendingRequest = null
            if (!isCurrent(ticket)) {
                request.cancelQueued()
                return@Runnable
            }
            try {
                taskRequest = request
                task = worker.submit {
                    request.run { snapshot -> recognize(snapshot, ticket, resourceTicket) }
                }
            } catch (_: RejectedExecutionException) {
                request.cancelQueued()
                taskRequest = null
                if (isCurrent(ticket)) deliver(HandwritingResult.Retry)
            }
        }
        pending = runnable
        pendingRequest = request
        if (!handler.postDelayed(runnable, DEBOUNCE_MS)) {
            pending = null
            pendingRequest = null
            request.cancelQueued()
        }
    }

    private fun recognize(strokes: List<FloatArray>, ticket: Long, resourceTicket: Long) {
        val cancelled = { !isCurrent(ticket) || resourceRevision() != resourceTicket ||
            Thread.currentThread().isInterrupted }
        var fatal: Error? = null
        val outcome = if (cancelled()) HandwritingResult.Retry else {
            val result = try {
                if (preparedResourceRevision != resourceTicket) {
                    recognizer?.close()
                    recognizer = null
                    preparedResourceRevision = resourceTicket
                }
                val engine = recognizer ?: createRecognizer().also { recognizer = it }
                Result.success(engine.recognize(strokes, cancelled))
            } catch (error: Throwable) {
                Result.failure(error)
            }
            result.fold({ HandwritingResult.Candidates(it) }, { error ->
                runCatching { recognizer?.close() }
                recognizer = null
                when (error) {
                    is HandwritingResourceUnavailableException -> HandwritingResult.ResourceUnavailable
                    is InterruptedException -> { Thread.currentThread().interrupt(); return }
                    is CancellationException -> HandwritingResult.Retry
                    is Exception, is LinkageError -> HandwritingResult.Retry
                    else -> {
                        if (error is Error) fatal = error
                        HandwritingResult.Retry
                    }
                }
            })
        }
        postResult(ticket) {
            deliver(if (resourceRevision() == resourceTicket) outcome else HandwritingResult.Retry)
        }
        fatal?.let { throw it }
    }

    private fun isCurrent(ticket: Long): Boolean = !closed && generation.get() == ticket

    private fun postResult(ticket: Long, publish: () -> Unit) {
        lateinit var callback: Runnable
        callback = Runnable {
            synchronized(deliveryLock) { if (delivery === callback) delivery = null }
            if (isCurrent(ticket)) publish()
        }
        synchronized(deliveryLock) {
            if (!isCurrent(ticket)) return
            delivery?.let(handler::removeCallbacks)
            delivery = callback
            if (!postMain(callback)) delivery = null
        }
    }

    fun invalidate() {
        val ticket = generation.incrementAndGet()
        if (Looper.myLooper() == handler.looper) clearPending()
        else handler.post { if (generation.get() == ticket) clearPending() }
    }

    private fun clearPending() {
        pending?.let(handler::removeCallbacks)
        pending = null
        pendingRequest?.cancelQueued()
        pendingRequest = null
        task?.cancel(true)
        task = null
        taskRequest?.cancelQueued()
        taskRequest = null
        synchronized(deliveryLock) { delivery?.let(handler::removeCallbacks); delivery = null }
        BoundedExecutors.purge(worker)
    }

    override fun close() {
        check(Looper.myLooper() == handler.looper)
        if (closed) return
        closed = true
        invalidate()
        try {
            worker.execute { runCatching { recognizer?.close() }; recognizer = null }
        } catch (_: RejectedExecutionException) { /* The worker has already stopped. */ }
        worker.shutdown()
    }

    private companion object {
        const val DEBOUNCE_MS = 180L
    }
}
