package dev.zeroinput.ime.clipboardguard

/** Worker-confined policy. Every destructive action rechecks its external lease. */
internal class ClipboardGuardSession(
    private val clipboard: SystemClipboardPort,
    private val mayAccess: () -> Boolean,
    private val newId: () -> String,
    private val mayMonitor: () -> Boolean = mayAccess,
) {
    var state = ClipboardGuardState()
        private set
    private var monitoredTimestamp: Long? = null
    private var uncertainClear: Long? = null

    fun start(options: ClipboardGuardOptions, monitor: Boolean = true) {
        val normalized = options.normalized()
        state = ClipboardGuardState(normalized)
        monitoredTimestamp = null
        if (!normalized.listening) return
        if (!monitor || !mayMonitor()) {
            state = state.copy(status = ClipboardGuardStatus.UNAVAILABLE)
            return
        }
        try {
            if (normalized.clearMode == ClipboardClearMode.AUTOMATIC) {
                state = state.copy(status = ClipboardGuardStatus.WAITING)
                changed()
                return
            }
            monitoredTimestamp = clipboard.timestamp()
            state = state.copy(status = ClipboardGuardStatus.WAITING)
        } catch (failure: RuntimeException) {
            failed(failure)
        }
    }

    fun changed() {
        if (!state.options.listening || !mayMonitor()) {
            stop()
            return
        }
        val timestamp = try {
            clipboard.timestamp()
        } catch (failure: RuntimeException) {
            failed(failure)
            return
        }
        if (state.status == ClipboardGuardStatus.BLOCKED || state.status == ClipboardGuardStatus.FAILED) {
            // Successful metadata access does not establish that an earlier clear succeeded.
            val unresolved = timestamp != null && timestamp == uncertainClear
            state = state.copy(status = if (unresolved) ClipboardGuardStatus.FAILED else ClipboardGuardStatus.WAITING,
                ticket = null, accessIssue = null, eventId = null)
        }
        // Rechecking a fresh subscription must preserve a pending manual inspection.
        // Once revoked, that inspection cannot suppress an independent listener event.
        val inspected = state.ticket?.takeIf { it.userRequested }
        if (timestamp == (inspected?.timestamp ?: monitoredTimestamp)) return
        monitoredTimestamp = timestamp
        if (timestamp == null) {
            state = state.copy(status = ClipboardGuardStatus.WAITING, ticket = null, eventId = null)
            return
        }
        val ticket = ClipboardGuardTicket(newId(), timestamp)
        state = state.copy(status = ClipboardGuardStatus.CHANGED, ticket = ticket, eventId = ticket.id, accessIssue = null)
        if (state.options.clearMode == ClipboardClearMode.AUTOMATIC) clear(ticket.id, automatic = true)
    }

    /** A foreground command inspects existing content without silently applying automatic mode. */
    fun inspectCurrent(isActive: () -> Boolean): ClipboardGuardState {
        if (!state.options.listening || !mayAccess() || !isActive()) return state.copy(ticket = null)
        try {
            val timestamp = clipboard.timestamp()
            if (!mayAccess() || !isActive()) return state.copy(ticket = null)
            state = state.copy(
                status = if (timestamp == null) ClipboardGuardStatus.EMPTY else ClipboardGuardStatus.INSPECTED,
                ticket = timestamp?.let { ClipboardGuardTicket(newId(), it, userRequested = true) },
                accessIssue = null,
                eventId = null,
            )
        } catch (failure: RuntimeException) { failed(failure) }
        return state
    }

    fun dismissInspection(id: String): Boolean {
        val ticket = state.ticket ?: return false
        if (!ticket.userRequested || ticket.id != id) return false
        val idle = if (mayMonitor()) ClipboardGuardStatus.WAITING else ClipboardGuardStatus.UNAVAILABLE
        state = state.copy(status = idle, ticket = null)
        return true
    }

    fun clear(
        id: String,
        authenticate: () -> Boolean = { false },
        isActive: () -> Boolean = { true },
        automatic: Boolean = false,
    ): ClipboardClearResult {
        val ticket = state.ticket
        if (ticket == null || ticket.id != id) return ClipboardClearResult.EXPIRED
        if (!state.options.listening ||
            (state.options.clearMode == ClipboardClearMode.NONE && !ticket.userRequested) ||
            !mayAccess() || (!ticket.userRequested && !mayMonitor()) || !isActive()
        ) {
            if (automatic) state = state.copy(ticket = null, status = ClipboardGuardStatus.WAITING)
            return ClipboardClearResult.EXPIRED
        }
        if (state.options.authenticate && !authenticate()) return ClipboardClearResult.AUTHENTICATION_REQUIRED
        if (automatic && uncertainClear == ticket.timestamp) {
            state = state.copy(ticket = null, status = ClipboardGuardStatus.FAILED)
            return ClipboardClearResult.FAILED
        }
        return try {
            if (clipboard.timestamp() != ticket.timestamp || !mayAccess() ||
                (!ticket.userRequested && !mayMonitor()) || !isActive()) {
                state = state.copy(ticket = null, status = ClipboardGuardStatus.WAITING)
                ClipboardClearResult.EXPIRED
            } else {
                // Android has no atomic compare-and-clear API; a new clip can still win this gap.
                monitoredTimestamp = ticket.timestamp
                uncertainClear = ticket.timestamp
                clipboard.clear()
                state = state.copy(ticket = null, status = ClipboardGuardStatus.CLEARED)
                if (clipboard.timestamp() == null) {
                    monitoredTimestamp = null
                    uncertainClear = null
                    ClipboardClearResult.CLEARED
                } else {
                    state = state.copy(status = ClipboardGuardStatus.FAILED)
                    ClipboardClearResult.FAILED
                }
            }
        } catch (failure: RuntimeException) {
            failed(failure)
            ClipboardClearResult.FAILED
        }
    }

    private fun failed(failure: RuntimeException) {
        val issue = (failure as? ClipboardAccessException)?.issue
        state = state.copy(status = if (issue == null) ClipboardGuardStatus.FAILED else ClipboardGuardStatus.BLOCKED,
            ticket = null, accessIssue = issue)
    }

    fun stop() {
        monitoredTimestamp = null
        state = state.copy(ticket = null, status = if (state.options.listening) {
            ClipboardGuardStatus.UNAVAILABLE
        } else ClipboardGuardStatus.OFF)
    }
}
