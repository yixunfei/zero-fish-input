package dev.zeroinput.ime.localmodel

import dev.zeroinput.ai.api.AiRequestHandle
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** A reservation covers the entire job, including capture, native release and lease closure. */
internal class LocalModelExecutor : AutoCloseable {
    private val active = AtomicReference<Task>()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "zeroinput-local-model") }
    private val deadlines = ScheduledThreadPoolExecutor(1) { Thread(it, "zeroinput-local-model-deadline") }
        .apply { removeOnCancelPolicy = true }

    fun submit(modelId: String, timeoutMillis: Long, work: (Task) -> Unit): AiRequestHandle? {
        require(timeoutMillis in 1..120_000)
        val task = Task(modelId)
        if (!active.compareAndSet(null, task)) return null
        val deadline = try {
            deadlines.schedule({ task.cancel() }, timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            active.compareAndSet(task, null)
            return null
        }
        return try {
            worker.execute {
                try { work(task) }
                finally {
                    deadline.cancel(false)
                    active.compareAndSet(task, null)
                }
            }
            task
        } catch (_: RejectedExecutionException) {
            deadline.cancel(false)
            active.compareAndSet(task, null)
            null
        }
    }

    fun cancel(modelId: String) { active.get()?.takeIf { it.modelId == modelId }?.cancel() }

    fun cancelActive() { active.get()?.cancel() }

    override fun close() {
        cancelActive()
        deadlines.shutdownNow()
        worker.shutdownNow()
    }

    internal class Task(val modelId: String) : AiRequestHandle {
        private val monitor = Any()
        private var onCancel: (() -> Unit)? = null

        @Volatile
        var cancelled = false
            private set

        fun registerCancellation(signal: () -> Unit): AutoCloseable = synchronized(monitor) {
            check(onCancel == null)
            if (cancelled) signal() else onCancel = signal
            AutoCloseable { synchronized(monitor) { if (onCancel === signal) onCancel = null } }
        }

        override fun cancel() {
            synchronized(monitor) {
                if (cancelled) return
                cancelled = true
                val signal = onCancel
                onCancel = null
                signal?.invoke()
            }
        }
    }
}
