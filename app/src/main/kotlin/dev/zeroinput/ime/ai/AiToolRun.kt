package dev.zeroinput.ime.ai

import dev.zeroinput.ai.api.*
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

internal enum class AiToolRunState { IDLE, THINKING, APPROVAL, EXECUTING, COMPLETED, FAILED, STOPPED }
internal enum class AiTaskInterruption {
    STOPPED, UNCERTAIN, REMOTE_UNCERTAIN;

    fun event() = AiToolRunEvent(AiToolRunState.STOPPED, failure = when (this) {
        STOPPED -> null
        UNCERTAIN -> AiToolRunFailure.UNCERTAIN
        REMOTE_UNCERTAIN -> AiToolRunFailure.REMOTE_UNCERTAIN
    })
}

/** True only once the reviewed target operation can have reached its destination. */
internal interface AiDispatchHandle : AiRequestHandle {
    val dispatched: Boolean
}

internal enum class AiToolRunFailure {
    UNAVAILABLE, INVALID_CALL, LIMIT, ROUND_LIMIT, MODEL, EXECUTION, UNCERTAIN, REMOTE_UNCERTAIN, CATALOG_CHANGED
}
internal class AiToolRunEvent(val state: AiToolRunState, val message: String = "",
    val approval: String? = null, val call: AiToolCall? = null, val tool: AiToolDefinition? = null,
    val result: AiToolResult? = null, val failure: AiToolRunFailure? = null, val networkFailure: AiNetworkFailure? = null) {
    val interruption: AiTaskInterruption? get() = when (failure) {
        AiToolRunFailure.UNCERTAIN -> AiTaskInterruption.UNCERTAIN
        AiToolRunFailure.REMOTE_UNCERTAIN -> AiTaskInterruption.REMOTE_UNCERTAIN
        else -> AiTaskInterruption.STOPPED.takeIf { state == AiToolRunState.STOPPED }
    }
    override fun toString() = "AiToolRunEvent(state=$state)"
}

/** One bounded serial task. Every callback is fenced before it can change state. */
internal class AiToolRun(
    private val provider: AiToolProvider,
    private val allowed: () -> Boolean,
    private val post: (() -> Unit) -> Boolean,
    private val schedule: (Long, () -> Unit) -> AutoCloseable,
    private val changed: (AiToolRunEvent) -> Unit,
    private val terminalRejected: () -> Unit = {},
) : AutoCloseable {
    companion object {
        const val MAX_MODEL_ROUNDS = 20
    }

    private val lock = Any()
    private val generation = AtomicLong()
    private var active: Task? = null
    private var closed = false
    private var pendingTerminal: AiToolRunEvent? = null
    val running get() = synchronized(lock) { active != null || pendingTerminal != null }

    fun start(request: AiToolRequest, executors: Map<String, AiToolExecutor>): Boolean = synchronized(lock) {
        if (closed || active != null || pendingTerminal != null || !allowed() || request.turns.isNotEmpty() ||
            request.tools.any { it.name !in executors }) return false
        val schemas = runCatching { request.tools.associate { it.name to AiToolJson.schema(it.schema) } }.getOrNull() ?: return false
        val task = Task(generation.incrementAndGet(), request, executors.toMap(), schemas)
        active = task
        try {
            val timer = schedule(300_000) {
                val expire = { synchronized(lock) { if (active === task) task.fail(AiToolRunFailure.LIMIT) } }
                if (!post(expire)) expire()
            }
            if (active === task) task.deadline = timer else timer.close()
        } catch (_: Exception) { task.fail(AiToolRunFailure.UNAVAILABLE); return false }
        task.next()
        true
    }

    fun approve(token: String, accepted: Boolean): Boolean = synchronized(lock) {
        val task = active ?: return false
        if (!task.current()) { task.fail(AiToolRunFailure.UNAVAILABLE); return false }
        task.approve(token, accepted)
    }
    fun interruption(): AiTaskInterruption? = synchronized(lock) { active?.interruption() ?: pendingTerminal?.interruption }

    fun stop(report: Boolean = true): AiTaskInterruption? = stopTask(report, closing = false)
    override fun close() { stopTask(report = false, closing = true) }

    private fun stopTask(report: Boolean, closing: Boolean): AiTaskInterruption? {
        val outcome: AiTaskInterruption
        val detached = synchronized(lock) {
            if (closing) closed = true
            val task = active ?: run {
                // Ordinary stop must not revoke a completed turn awaiting its owner callback.
                if (report) return null
                val interruption = pendingTerminal?.interruption
                pendingTerminal = null
                generation.incrementAndGet()
                return interruption
            }
            outcome = task.interruption()
            task.detach(outcome.event(), report)
        }
        runCatching { detached?.cancel() }
        return outcome
    }

    // Queue only a generation. Revoking delivery can release the private answer immediately.
    private fun postTerminal(event: AiToolRunEvent, token: Long) {
        pendingTerminal = event
        val accepted = post {
            synchronized(lock) {
                if (generation.get() == token && !closed) {
                    val terminal = pendingTerminal
                    pendingTerminal = null
                    if (terminal != null) changed(terminal)
                }
            }
        }
        if (!accepted && generation.get() == token && pendingTerminal != null) {
            pendingTerminal = null
            terminalRejected()
        }
    }

    private inner class Task(val token: Long, private var request: AiToolRequest?,
        private var executors: Map<String, AiToolExecutor>, private var schemas: Map<String, org.json.JSONObject>) {
        var deadline: AutoCloseable? = null
        var state = AiToolRunState.IDLE
        var pendingTool: AiToolDefinition? = null
        private var pending: AiToolCall? = null
        private var approval: String? = null
        private var continuation = emptyList<AiToolContinuation>()
        private var turns = emptyList<AiToolTurn>()
        private val used = mutableSetOf<String>()
        private var rounds = 0
        private var serial = 0L
        private var handle: AiRequestHandle? = null

        fun interruption(): AiTaskInterruption {
            if (state != AiToolRunState.EXECUTING || (handle as? AiDispatchHandle)?.dispatched == false)
                return AiTaskInterruption.STOPPED
            return when (pendingTool?.effect) {
                AiToolEffect.WRITE -> AiTaskInterruption.UNCERTAIN
                AiToolEffect.REMOTE -> AiTaskInterruption.REMOTE_UNCERTAIN
                else -> AiTaskInterruption.STOPPED
            }
        }

        fun current() = active === this && generation.get() == token && !closed && allowed()
        private fun emit(event: AiToolRunEvent): Boolean {
            state = event.state
            val accepted = post { synchronized(lock) { if (generation.get() == token && !closed) changed(event) } }
            if (!accepted) fail(AiToolRunFailure.UNAVAILABLE)
            return accepted
        }
        fun next() {
            if (!current()) return fail(AiToolRunFailure.UNAVAILABLE)
            if (rounds >= MAX_MODEL_ROUNDS) return fail(AiToolRunFailure.ROUND_LIMIT)
            if (turns.size >= 40) return fail(AiToolRunFailure.LIMIT)
            val base = request ?: return fail(AiToolRunFailure.UNAVAILABLE)
            rounds++; val ticket = ++serial
            val next = runCatching { AiToolRequest(base.input, base.tools, base.workspace, turns, base.model) }.getOrNull()
                ?: return fail(AiToolRunFailure.LIMIT)
            if (!emit(AiToolRunEvent(AiToolRunState.THINKING)) || !current()) return
            try {
                val launched = provider.request(next, modelCallback(ticket))
                if (current() && serial == ticket && state == AiToolRunState.THINKING) handle = launched else launched.cancel()
            } catch (error: Exception) { modelFailed(error) }
        }

        private fun modelCallback(ticket: Long): (Result<AiToolResponse>) -> Unit {
            val owner = WeakReference(this); val dispatcher = post; val mutex = lock
            return { result ->
                val accepted = dispatcher { owner.get()?.let { task -> synchronized(mutex) { task.modelFinished(ticket, result) } } }
                if (!accepted) owner.get()?.let { task -> synchronized(mutex) { task.deliveryFailed() } }
            }
        }
        private fun modelFinished(ticket: Long, result: Result<AiToolResponse>) {
            if (active !== this || ticket != serial || state != AiToolRunState.THINKING) return
            if (!current()) return fail(AiToolRunFailure.UNAVAILABLE)
            handle = null; serial++
            result.fold(::response, ::modelFailed)
        }
        private fun modelFailed(error: Throwable) {
            end(AiToolRunEvent(AiToolRunState.FAILED, failure = AiToolRunFailure.MODEL,
                networkFailure = (error as? AiProviderError.Network)?.reason))
        }
        private fun deliveryFailed() { if (active === this) fail(AiToolRunFailure.UNAVAILABLE) }

        private fun response(response: AiToolResponse) {
            val call = response.call ?: return end(AiToolRunEvent(AiToolRunState.COMPLETED, response.message))
            // Never offer an action if its result cannot be sent back for a final answer.
            if (rounds >= MAX_MODEL_ROUNDS) return fail(AiToolRunFailure.ROUND_LIMIT)
            val tool = request?.tools?.singleOrNull { it.name == call.name }
            if (tool == null || !used.add(call.id) || used.size > 40) return fail(AiToolRunFailure.INVALID_CALL)
            try {
                val args = AiToolJson.arguments(schemas.getValue(call.name), call.arguments)
                if (tool.origin == AiToolOrigin.FILE) when (call.name) {
                    AiFileTools.SAVE -> AiFileTools.output(args)
                    AiFileTools.SEARCH -> AiFileTools.requireSearchQuery(args.getString("query"))
                }
            } catch (_: Exception) { return fail(AiToolRunFailure.INVALID_CALL) }
            pending = call; pendingTool = tool; continuation = response.continuation
            approval = UUID.randomUUID().toString()
            emit(AiToolRunEvent(AiToolRunState.APPROVAL, response.message, approval, call, tool))
        }

        fun approve(token: String, accepted: Boolean): Boolean {
            if (state != AiToolRunState.APPROVAL || approval != token) return false
            val call = pending ?: return false
            approval = null
            if (!accepted) {
                finished(AiToolResult(call.id, AiToolResultStatus.REJECTED, "The user declined this operation."))
                return true
            }
            val executor = executors[call.name] ?: run { fail(AiToolRunFailure.UNAVAILABLE); return false }
            val ticket = ++serial
            if (!emit(AiToolRunEvent(AiToolRunState.EXECUTING, call = call, tool = pendingTool)) || !current()) return false
            try {
                val launched = executor.execute(call, executionCurrent(ticket), executionCallback(ticket))
                if (current() && serial == ticket && state == AiToolRunState.EXECUTING) handle = launched else launched.cancel()
            } catch (_: Exception) {
                // Executors report dispatched failures via their completion callback.
                if (current() && serial == ticket) fail(AiToolRunFailure.EXECUTION)
            }
            return true
        }

        private fun executionCurrent(ticket: Long): () -> Boolean {
            val owner = WeakReference(this); val mutex = lock
            return { owner.get()?.let { task -> synchronized(mutex) { task.current() && ticket == task.serial && task.state == AiToolRunState.EXECUTING } } == true }
        }
        private fun executionCallback(ticket: Long): (AiToolResult) -> Unit {
            val owner = WeakReference(this); val dispatcher = post; val mutex = lock
            return { result ->
                val accepted = dispatcher { owner.get()?.let { task -> synchronized(mutex) { task.executionFinished(ticket, result) } } }
                if (!accepted) owner.get()?.let { task -> synchronized(mutex) { task.deliveryFailed() } }
            }
        }
        private fun executionFinished(ticket: Long, result: AiToolResult) {
            if (active !== this || ticket != serial || state != AiToolRunState.EXECUTING) return
            if (!current()) return fail(AiToolRunFailure.UNAVAILABLE)
            handle = null; serial++; finished(result)
        }

        private fun finished(result: AiToolResult) {
            val call = pending ?: return fail(AiToolRunFailure.INVALID_CALL)
            if (result.callId != call.id) return fail(AiToolRunFailure.INVALID_CALL)
            if (result.status == AiToolResultStatus.CATALOG_CHANGED) return fail(AiToolRunFailure.CATALOG_CHANGED)
            if (result.status == AiToolResultStatus.UNKNOWN) return fail(
                if (pendingTool?.effect == AiToolEffect.REMOTE) AiToolRunFailure.REMOTE_UNCERTAIN else AiToolRunFailure.UNCERTAIN)
            if (pendingTool?.effect != AiToolEffect.READ && result.status == AiToolResultStatus.FAILED) return fail(AiToolRunFailure.EXECUTION)
            turns = turns + AiToolTurn(call, result, continuation)
            if (!emit(AiToolRunEvent(AiToolRunState.EXECUTING, call = call, tool = pendingTool, result = result))) return
            pending = null; pendingTool = null; continuation = emptyList()
            val ticket = serial
            val accepted = post { synchronized(lock) {
                if (active === this && ticket == serial) {
                    if (current()) next() else fail(AiToolRunFailure.UNAVAILABLE)
                }
            } }
            if (!accepted) fail(AiToolRunFailure.UNAVAILABLE)
        }
        fun fail(reason: AiToolRunFailure) {
            val failure = if (handle is AiDispatchHandle) interruption().event().failure ?: reason else reason
            end(AiToolRunEvent(AiToolRunState.FAILED, failure = failure))
        }
        private fun end(event: AiToolRunEvent) {
            val old = detach(event, report = true)
            runCatching { old?.cancel() }
        }
        fun detach(event: AiToolRunEvent, report: Boolean): AiRequestHandle? {
            if (active !== this) return null
            active = null; serial++; state = event.state
            runCatching { deadline?.close() }; deadline = null
            val oldHandle = handle; handle = null
            request = null; executors = emptyMap(); schemas = emptyMap(); turns = emptyList()
            pending = null; pendingTool = null; continuation = emptyList(); approval = null; used.clear()
            // Invalidate executors via active/serial before cancellation can deliver a callback.
            val endedGeneration = generation.incrementAndGet()
            if (report) postTerminal(event, endedGeneration)
            return oldHandle
        }
    }
}
