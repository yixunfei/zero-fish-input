package dev.zeroinput.ime

import dev.zeroinput.engine.api.InputEngine
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.core.PreparedInputEngine
import dev.zeroinput.ime.ui.InputEngineStatus
import java.util.concurrent.ExecutorService

/** Editor-only warm-up state. Only the coordinator and delivery queue run off the IME thread. */
internal class EditorEngineWarmup(
    executor: ExecutorService,
    prepare: (EngineWarmupRequest) -> InputEngine?,
    post: (Runnable) -> Boolean,
    removePosted: (Runnable) -> Unit,
    private val matches: (EngineWarmupRequest) -> Boolean,
    private val canAdopt: () -> Boolean,
    private val beforeAdoption: () -> Unit,
    private val adopt: (PreparedInputEngine) -> Boolean,
    private val render: (adopted: Boolean) -> Unit,
) : AutoCloseable {
    private val delivery = EngineWarmupResultDelivery(post, removePosted = removePosted, deliver = ::receive)
    private val coordinator = EngineWarmupCoordinator(executor, prepare, delivery::offer)
    private var pending: EngineWarmupRequest? = null
    private var ticket: Long? = null
    private var installed: EngineWarmupRequest? = null
    private var unavailable: EngineWarmupRequest? = null
    private var closed = false
    var retryWhenIdle = false
        private set

    /** Called from the key path. Compare existing snapshots before allocating a request. */
    fun needsRequest(state: InputSessionState, force: Boolean): Boolean {
        if (closed) return false
        if (!state.privacy.suggestionsAllowed) {
            cancel()
            return false
        }
        if (state.engineDescriptor != null && installed?.let(matches) == true) return false
        if (!force && unavailable?.let(matches) == true) return false
        if (pending?.let(matches) == true) {
            if (!lostPreparation()) return false
            // Interrupted preparation or a rejected main-thread post has no callback to retire it.
            unavailable = pending
            pending = null
            ticket = null
            if (!force) {
                render(false)
                return false
            }
        }
        // A rejected restoration must not create and discard another engine on every key.
        if (state.snapshot.isComposing && (retryWhenIdle || state.languagePackKey != null || !canAdopt())) {
            retryWhenIdle = true
            return false
        }
        return true
    }

    fun request(request: EngineWarmupRequest) {
        if (closed || !request.privacy.suggestionsAllowed || !matches(request)) return
        val previous = ticket
        installed = null
        unavailable = null
        retryWhenIdle = false
        pending = request
        ticket = null
        previous?.let(delivery::discardThrough)
        // Removing a posted callback can itself cancel or replace this request.
        if (pending !== request || ticket != null) return
        ticket = coordinator.request(request)
        if (ticket == null) {
            pending = null
            unavailable = request
        }
        render(false)
    }

    private fun lostPreparation() = ticket?.let { coordinator.endedWithoutDelivery(it, delivery) } == true

    fun status(state: InputSessionState?, configurationPending: Boolean, nativeFailed: Boolean): InputEngineStatus = when {
        closed || state == null || !state.privacy.suggestionsAllowed || state.language != InputLanguage.CHINESE ||
            state.languagePackKey != null -> InputEngineStatus.HIDDEN
        configurationPending -> InputEngineStatus.PENDING_CONFIGURATION
        state.engineDescriptor == null || nativeFailed || unavailable?.let(matches) == true -> InputEngineStatus.FAILED
        pending?.let(matches) == true && lostPreparation() -> InputEngineStatus.FAILED
        installed?.let(matches) == true -> InputEngineStatus.READY
        else -> InputEngineStatus.PREPARING
    }

    private fun receive(result: EngineWarmupResult) {
        // Delivery closes every unclaimed engine, including obsolete and rejected handoffs.
        if (!owns(result)) return
        val request = result.request
        var adopted = false
        try {
            if (!matches(request)) return
            when (result) {
                is EngineWarmupResult.Unavailable -> unavailable = request
                is EngineWarmupResult.Prepared -> {
                    if (!canAdopt()) {
                        retryWhenIdle = true
                        return
                    }
                    beforeAdoption()
                    if (!owns(result) || !matches(request)) return
                    if (!canAdopt()) {
                        retryWhenIdle = true
                        return
                    }
                    adopted = adopt(result.engine)
                    // Publishing the new snapshot may synchronously cancel or replace this request.
                    if (!owns(result) || !matches(request)) return
                    if (adopted) installed = request
                    retryWhenIdle = !adopted
                }
            }
        } finally {
            if (owns(result)) {
                pending = null
                ticket = null
            }
        }
        render(adopted)
    }

    private fun owns(result: EngineWarmupResult) = !closed && ticket == result.ticket && pending === result.request

    fun cancel() {
        val previous = ticket
        pending = null
        ticket = null
        installed = null
        unavailable = null
        retryWhenIdle = false
        coordinator.cancel()
        previous?.let(delivery::discardThrough)
    }

    override fun close() {
        if (closed) return
        closed = true
        cancel()
        delivery.close()
        coordinator.close()
    }
}
