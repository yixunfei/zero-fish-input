package dev.zeroinput.ime.localmodel

import dev.zeroinput.ai.api.AiRequestHandle
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** A reservation covers the entire job, including capture, native release and lease closure. */
internal class LocalModelExecutor : AutoCloseable {
    enum class Kind { DICTATION, CHAT, CARRIER }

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

    fun watchMemory(task: Task, lowMemory: () -> Boolean): AutoCloseable {
        val voice = if (task.kind == Kind.DICTATION) task.beginSpeechWatch() else null
        val check = try {
            memoryChecks.scheduleWithFixedDelay({
                try {
                    task.checkMemory(lowMemory)
                } catch (_: RuntimeException) {
                    // A transient check failure must not cancel future periodic checks.
                }
            }, 1, 1, TimeUnit.SECONDS)
        } catch (error: RejectedExecutionException) {
            voice?.close()
            throw error
        }
        return AutoCloseable {
            voice?.close()
            check.cancel(false)
        }
    }

    fun <T> submit(
        modelId: String, timeoutMillis: Long, afterRelease: (Task, T) -> Unit = { _, _ -> }, work: (Task) -> T,
    ): AiRequestHandle? = reserve(modelId, timeoutMillis, Kind.DICTATION, afterRelease, work)

    fun <T> submitText(
        modelId: String, timeoutMillis: Long, afterRelease: (Task, T) -> Unit = { _, _ -> }, work: (Task) -> T,
    ): AiRequestHandle? = reserve(modelId, timeoutMillis, Kind.CHAT, afterRelease, work)

    /** No queue or streaming. The owner must still check the workspace token before publishing. */
    fun submitCarrier(
        modelId: String, timeoutMillis: Long, afterRelease: (Task, ByteArray?) -> Unit, work: (Task) -> ByteArray?,
    ): AiRequestHandle? = reserve(modelId, timeoutMillis, Kind.CARRIER, { task, result ->
        if (task.cancelled) {
            result?.fill(0)
            afterRelease(task, null)
        } else afterRelease(task, result)
    }, work)

    private fun <T> reserve(
        modelId: String, timeoutMillis: Long, kind: Kind, afterRelease: (Task, T) -> Unit, work: (Task) -> T,
    ): AiRequestHandle? = synchronized(monitor) {
        require(timeoutMillis in 1..120_000)
        val current = active
        // Only an explicit chat request may wait for a cancelled chat reader.
        if (closed || waiting != null) return null
        if (current != null && (kind != Kind.CHAT || current.kind != Kind.CHAT || !current.cancelled)) return null
        val task = Task(modelId, kind)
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
                    val result = try {
                        usageListeners.forEach { it() }
                        work(task)
                    } finally {
                        deadline.cancel(false)
                        synchronized(monitor) { release(task) }
                    }
                    // A terminal listener may immediately submit another job. Never call it under the lock.
                    afterRelease(task, result)
                } finally {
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

    fun cancel(modelId: String) = cancelMatching { it.modelId == modelId }

    fun cancelChat() = cancelMatching { it.kind == Kind.CHAT }

    fun cancelActive() = cancelMatching { true }

    private fun cancelMatching(matches: (Task) -> Boolean) {
        val tasks = synchronized(monitor) { listOfNotNull(active, waiting).filter(matches) }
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

    internal class Task(val modelId: String, val kind: Kind = Kind.DICTATION) : AiRequestHandle {
        private val monitor = Any()
        private var onCancel: (() -> Unit)? = null
        private var speechWatch: Any? = null

        enum class Stop { CANCELLED, LOW_MEMORY, TIMEOUT }

        @Volatile
        var stopReason: Stop? = null
            private set
        val cancelled: Boolean get() = stopReason != null

        // Capture, cold load and ONNX inference share one reservation but have different cancellation hooks.
        fun beginSpeechWatch(): AutoCloseable = synchronized(monitor) {
            check(kind == Kind.DICTATION && speechWatch == null)
            val scope = Any()
            speechWatch = scope
            AutoCloseable { synchronized(monitor) { if (speechWatch === scope) speechWatch = null } }
        }

        private fun activeReader(): Any? = when {
            cancelled -> null
            kind == Kind.DICTATION -> speechWatch
            else -> onCancel
        }

        fun checkMemory(lowMemory: () -> Boolean) {
            val reader = synchronized(monitor) { activeReader() } ?: return
            if (!lowMemory()) return
            synchronized(monitor) {
                // The model may have finished or the user may have stopped it during the query.
                if (activeReader() === reader) stop(Stop.LOW_MEMORY)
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
