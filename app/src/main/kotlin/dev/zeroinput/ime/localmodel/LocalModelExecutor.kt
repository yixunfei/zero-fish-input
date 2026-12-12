package dev.zeroinput.ime.localmodel

import dev.zeroinput.ai.api.AiRequestHandle
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** A reservation covers the entire job, including capture, native release and lease closure. */
internal class LocalModelExecutor : AutoCloseable {
    private val monitor = Any()
    private var active: Task? = null
    private var waiting: Task? = null
    private var closed = false
    private val usageListeners = CopyOnWriteArrayList<() -> Unit>()

    fun activeModelId(): String? = synchronized(monitor) { active?.modelId }

    fun observeUsage(listener: () -> Unit): AutoCloseable {
        usageListeners += listener
        return AutoCloseable { usageListeners -= listener }
    }

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "zeroinput-local-model") }
    private val deadlines = ScheduledThreadPoolExecutor(1) { Thread(it, "zeroinput-local-model-deadline") }
        .apply { removeOnCancelPolicy = true }
    // A slow Android memory query must never delay a deadline or hold the task lock.
    private val memoryChecks = ScheduledThreadPoolExecutor(1) { Thread(it, "zeroinput-local-model-memory") }.apply {
        removeOnCancelPolicy = true
        setKeepAliveTime(15, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
    }

    fun watchTextMemory(task: Task, lowMemory: () -> Boolean): AutoCloseable {
        require(task.text)
        val check = memoryChecks.scheduleWithFixedDelay({ task.checkMemory(lowMemory) }, 1, 1, TimeUnit.SECONDS)
        return AutoCloseable { check.cancel(false) }
    }

    fun submit(modelId: String, timeoutMillis: Long, work: (Task) -> Unit): AiRequestHandle? =
        reserve(modelId, timeoutMillis, text = false, work = work)

    fun submitText(modelId: String, timeoutMillis: Long, work: (Task) -> Unit): AiRequestHandle? =
        reserve(modelId, timeoutMillis, text = true, work = work)

    private fun reserve(modelId: String, timeoutMillis: Long, text: Boolean, work: (Task) -> Unit): AiRequestHandle? = synchronized(monitor) {
        require(timeoutMillis in 1..120_000)
        val current = active
        // An explicit text request can wait for a cancelled text task to release its native reader.
        if (closed || waiting != null || current != null && (!text || !current.text || !current.cancelled)) return null
        val task = Task(modelId, text)
        if (current == null) active = task else waiting = task
        val deadline = try {
            deadlines.schedule({ task.expire() }, timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            release(task)
            return null
        }
        try {
            worker.execute {
                try {
                    usageListeners.forEach { it() }
                    work(task)
                }
                finally {
                    deadline.cancel(false)
                    synchronized(monitor) { release(task) }
                    usageListeners.forEach { it() }
                }
            }
            task
        } catch (_: RejectedExecutionException) {
            deadline.cancel(false)
            release(task)
            null
        }
    }

    private fun release(task: Task) {
        if (active === task) {
            active = waiting
            waiting = null
        } else if (waiting === task) waiting = null
    }

    fun cancel(modelId: String) {
        val tasks = synchronized(monitor) { listOfNotNull(active, waiting).filter { it.modelId == modelId } }
        tasks.forEach(Task::cancel)
    }

    fun cancelActive() {
        val tasks = synchronized(monitor) { listOfNotNull(active, waiting) }
        tasks.forEach(Task::cancel)
    }

    override fun close() {
        synchronized(monitor) { closed = true }
        cancelActive()
        usageListeners.clear()
        memoryChecks.shutdownNow()
        deadlines.shutdownNow()
        worker.shutdownNow()
    }

    internal class Task(val modelId: String, val text: Boolean = false) : AiRequestHandle {
        private val monitor = Any()
        private var onCancel: (() -> Unit)? = null

        enum class Stop { CANCELLED, LOW_MEMORY, TIMEOUT }

        @Volatile
        var stopReason: Stop? = null
            private set
        val cancelled: Boolean get() = stopReason != null

        fun checkMemory(lowMemory: () -> Boolean) {
            val reader = synchronized(monitor) { if (text) onCancel else null } ?: return
            if (!lowMemory()) return
            synchronized(monitor) {
                // The model may have finished or the user may have stopped it during the query.
                if (onCancel === reader) stop(Stop.LOW_MEMORY)
            }
        }

        fun registerCancellation(signal: () -> Unit): AutoCloseable = synchronized(monitor) {
            check(onCancel == null)
            if (cancelled) signal() else onCancel = signal
            AutoCloseable { synchronized(monitor) { if (onCancel === signal) onCancel = null } }
        }

        override fun cancel() = stop(Stop.CANCELLED)

        fun expire() = stop(Stop.TIMEOUT)

        private fun stop(reason: Stop) {
            synchronized(monitor) {
                if (cancelled) return
                stopReason = reason
                val signal = onCancel
                onCancel = null
                signal?.invoke()
            }
        }
    }
}
