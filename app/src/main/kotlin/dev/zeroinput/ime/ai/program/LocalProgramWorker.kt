package dev.zeroinput.ime.ai.program

import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.program.LocalProgram
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/** Shared admission across workbench pages. Ownership stays with the caller. */
internal object LocalProgramWorker {
    class Request {
        val admittedAt = System.nanoTime()
        private val stopped = AtomicBoolean()
        @Volatile var settled = false
            private set

        fun stop() { stopped.set(true) }
        fun isStopped() = stopped.get()
        fun settle() { settled = true }
    }

    private val occupied = AtomicBoolean()
    private val worker by lazy {
        BoundedExecutors.singleThread("zeroinput-local-program", queueCapacity = 1, idleTimeoutMillis = 1_000)
    }

    fun submit(
        request: Request,
        source: String,
        parameters: String,
        mode: LocalProgram.Mode,
        current: () -> Boolean,
        completed: (LocalProgram.Outcome) -> Unit,
    ): Boolean {
        if (!occupied.compareAndSet(false, true)) return false
        try {
            worker.execute {
                val result = try {
                    LocalProgram.execute(source, parameters, mode, request.admittedAt) {
                        request.isStopped() || !current()
                    }
                } finally {
                    occupied.set(false)
                }
                if (current() && !request.isStopped()) {
                    request.settle()
                    completed(result)
                }
            }
            return true
        } catch (_: RejectedExecutionException) {
            occupied.set(false)
            return false
        }
    }
}
