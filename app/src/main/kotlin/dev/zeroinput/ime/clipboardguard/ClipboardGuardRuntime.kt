package dev.zeroinput.ime.clipboardguard

import dev.zeroinput.ime.concurrency.recoverable
import android.content.ComponentName
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import dev.zeroinput.ime.ZeroInputService
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.security.AuthenticationGrant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal sealed interface ClipboardInspection {
    data class Completed(val state: ClipboardGuardState) : ClipboardInspection
    data object Busy : ClipboardInspection
    data object Expired : ClipboardInspection
}

/** Application-owned runtime; only the worker touches clipboard APIs and session policy. */
internal class ClipboardGuardRuntime(
    private val context: Context,
    private val preferences: ClipboardGuardPreferences,
    private val createClipboard: () -> SystemClipboardPort = { AndroidSystemClipboard(context) },
    private val isDefaultIme: () -> Boolean = { isSelectedIme(context) },
    private val worker: ExecutorService = BoundedExecutors.singleThread("zeroinput-clipboard-guard", 8),
    private val registerDefaultImeObserver: (ContentObserver) -> Unit = { observer ->
        context.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD), false, observer)
    },
    private val unregisterDefaultImeObserver: (ContentObserver) -> Unit = { observer ->
        context.contentResolver.unregisterContentObserver(observer)
    },
) : AutoCloseable {
    private val submissionLock = Any()
    private val main = Handler(Looper.getMainLooper())
    private val observedChanges = AtomicLong()
    private val revision = AtomicLong()
    private val imeAttached = AtomicBoolean()
    private val refreshQueued = AtomicBoolean()
    private val refreshAttempts = AtomicInteger()
    private val eventQueued = AtomicBoolean()
    private val clearQueued = AtomicBoolean()
    private class Inspection(val revision: Long, val active: () -> Boolean,
        val result: (ClipboardInspection) -> Unit, val automatic: Boolean)
    // Guarded by submissionLock. Only the newest automatic metadata check can wait.
    private var inspectQueued = false
    private var pendingAutomatic: Inspection? = null
    private val closed = AtomicBoolean()
    private val listeners = CopyOnWriteArrayList<(ClipboardGuardState) -> Unit>()
    private val notifications = ClipboardGuardNotifications(context)
    private val overlay = ClipboardGuardOverlay(context, currentState = { state })
    @Volatile private var options = ClipboardGuardOptions()
    @Volatile private var optionsRevision = -1L
    @Volatile var state = ClipboardGuardState(options)
        private set
    private var lease = -1L
    private var clipboard: SystemClipboardPort? = null
    private var session: ClipboardGuardSession? = null
    private var registration: AutoCloseable? = null
    private var observingDefaultIme = false
    private var retiredCaptureStateCleared = false
    private val defaultImeObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) { reconfigure() }
    }
    private val settingsObserver = preferences.observe(::reconfigure)

    init { reconfigure() }

    fun attachIme() {
        if (closed.get()) return
        imeAttached.set(true)
        reconfigure()
    }

    fun detachIme() {
        imeAttached.set(false)
        reconfigure()
    }

    fun observe(listener: (ClipboardGuardState) -> Unit): AutoCloseable {
        listeners += listener
        listener(state)
        return AutoCloseable { listeners -= listener }
    }

    fun retryMonitoring() { reconfigure() }

    fun previewOverlay(result: (Boolean) -> Unit) { main.post { result(overlay.preview(options)) } }

    /** ADR 0012 permits an automatic check after an explicit private copy in a still-bound editor. */
    fun protectAfterPrivateCopy(isActive: () -> Boolean) {
        val configured = preferences.options
        if (configured.listening && configured.clearMode == ClipboardClearMode.AUTOMATIC && state.options == configured) {
            // The deferred foreground slot must never retain a private-copy editor lease.
            synchronized(submissionLock) {
                if (!inspectQueued) inspectCurrent(isActive, result = {}, automatic = true)
            }
        }
    }

    fun inspectCurrent(isActive: () -> Boolean, result: (ClipboardInspection) -> Unit,
        automatic: Boolean = false): Boolean = synchronized(submissionLock) {
        val request = Inspection(revision.get(), isActive, result, automatic)
        if (closed.get() || (inspectQueued && !automatic)) {
            rejectInspection(request)
            return@synchronized false
        }
        if (!inspectQueued) return@synchronized enqueueInspection(request)
        pendingAutomatic?.let { stale -> main.post { stale.result(ClipboardInspection.Expired) } }
        pendingAutomatic = request
        true
    }

    private fun rejectInspection(request: Inspection) {
        main.post {
            val expired = closed.get() || request.revision != revision.get() || !request.active()
            request.result(if (expired) ClipboardInspection.Expired else ClipboardInspection.Busy)
        }
    }

    private fun enqueueInspection(request: Inspection): Boolean {
        inspectQueued = true
        val accepted = enqueue {
            try {
                inspect(request)
            } catch (failure: RuntimeException) {
                if (failure is java.util.concurrent.CancellationException) throw failure
                main.post {
                    request.result(if (closed.get() || !request.active()) ClipboardInspection.Expired
                        else ClipboardInspection.Completed(ClipboardGuardState(options, ClipboardGuardStatus.FAILED)))
                }
                throw failure
            } finally {
                synchronized(submissionLock) {
                    inspectQueued = false
                    val pending = pendingAutomatic
                    pendingAutomatic = null
                    if (pending != null) enqueueInspection(pending)
                }
            }
        }
        if (!accepted) {
            inspectQueued = false
            rejectInspection(request)
        }
        return accepted
    }

    private fun inspect(request: Inspection) {
        fun current() = !closed.get() && request.revision == revision.get() &&
            optionsRevision == preferences.revision() && request.active()
        if (!current() || !mayAccess() || (request.automatic && options.clearMode != ClipboardClearMode.AUTOMATIC)) {
            main.post { request.result(ClipboardInspection.Expired) }
            return
        }
        val policy = session ?: newSession().also { session = it; it.start(options, monitor = false) }
        val inspected = policy.inspectCurrent(::current)
        if (request.automatic) {
            inspected.ticket?.let { policy.clear(it.id, isActive = ::current, automatic = true) }
        }
        if (current() && (inspected.status == ClipboardGuardStatus.EMPTY || inspected.ticket != null)) {
            subscribeIfEligible(policy)
        }
        val next = policy.state
        if (current()) publish(next, announce = false)
        else if (!request.automatic) inspected.ticket?.let { policy.dismissInspection(it.id) }
        main.post {
            val valid = current() && state === next && (next.ticket == inspected.ticket ||
                request.automatic && next.ticket == null)
            if (!valid && !request.automatic) inspected.ticket?.let { dismissInspection(it.id) }
            request.result(if (valid) ClipboardInspection.Completed(next) else ClipboardInspection.Expired)
        }
    }

    fun dismissInspection(id: String) {
        val expected = revision.get()
        fun submit(attempt: Int) {
            if (closed.get() || expected != revision.get() ||
                state.ticket?.takeIf { it.userRequested }?.id != id) return
            val accepted = enqueue {
                val policy = session ?: return@enqueue
                if (expected == revision.get() && policy.dismissInspection(id)) publish(policy.state, announce = false)
            }
            if (!accepted && attempt < MAX_REFRESH_RETRIES) {
                main.postDelayed({ submit(attempt + 1) }, retryDelay(attempt + 1))
            }
        }
        submit(0)
    }

    fun clear(id: String, grant: AuthenticationGrant?, isActive: () -> Boolean, result: (ClipboardClearResult) -> Unit) {
        if (closed.get()) {
            main.post { result(ClipboardClearResult.EXPIRED) }
            return
        }
        if (!clearQueued.compareAndSet(false, true)) {
            main.post { result(ClipboardClearResult.BUSY) }
            return
        }
        val expected = revision.get()
        enqueue {
            try {
                val outcome = if (expected != revision.get()) ClipboardClearResult.EXPIRED else {
                    session?.clear(id, authenticate = { grant?.consume() == true },
                        isActive = {
                            expected == revision.get() && isActive() &&
                                (grant == null || SystemClock.elapsedRealtime() < grant.deadlineMillis)
                        }) ?: ClipboardClearResult.EXPIRED
                }
                main.post { result(outcome) }
                if (expected == revision.get()) publish(session?.state ?: state)
            } finally {
                clearQueued.set(false)
            }
        }.also { accepted ->
            if (!accepted) {
                clearQueued.set(false)
                main.post { result(ClipboardClearResult.FAILED) }
            }
        }
    }

    fun observationVersion(): Long = observedChanges.get()

    /** Called only after the explicit combined action has committed the vault body. */
    fun clearSavedImport(timestamp: Long?, observation: Long, isActive: () -> Boolean,
                         result: (ClipboardClearResult) -> Unit) {
        if (timestamp == null || timestamp <= 0) {
            main.post { result(ClipboardClearResult.EXPIRED) }
            return
        }
        if (!clearQueued.compareAndSet(false, true)) {
            main.post { result(ClipboardClearResult.BUSY) }
            return
        }
        val expected = revision.get()
        val accepted = enqueue {
            fun eligible(): Boolean {
                val current = preferences.options
                return !closed.get() && revision.get() == expected && observation == observationVersion() &&
                    current.foregroundImport && !current.authenticate && isActive()
            }
            val outcome = try {
                val port = clipboard ?: createClipboard().also { clipboard = it }
                clearObservedImport(port, timestamp, ::eligible)
            } catch (_: RuntimeException) {
                ClipboardClearResult.FAILED
            } finally { clearQueued.set(false) }
            main.post { result(outcome) }
        }
        if (!accepted) {
            clearQueued.set(false)
            main.post { result(ClipboardClearResult.EXPIRED) }
        }
    }

    private fun reconfigure() {
        observedChanges.incrementAndGet()
        if (closed.get()) return
        revision.incrementAndGet()
        main.post { overlay.hide() }
        if (!refreshQueued.compareAndSet(false, true)) return
        refreshAttempts.set(0)
        enqueueRefresh()
    }

    private fun enqueueRefresh() {
        if (closed.get()) {
            refreshQueued.set(false)
            return
        }
        if (enqueue {
            try {
                refresh()
            } finally {
                refreshAttempts.set(0)
                // A caller that still saw the old reservation has already advanced revision.
                // Later callers can reserve the next refresh themselves.
                refreshQueued.set(false)
                if (!closed.get() && lease != revision.get() && refreshQueued.compareAndSet(false, true)) {
                    enqueueRefresh()
                }
            }
        }) return
        // A full worker queue must never move clipboard or preference work onto
        // the caller, which may be the IME input thread. Retry asynchronously.
        val attempt = refreshAttempts.incrementAndGet()
        if (attempt > MAX_REFRESH_RETRIES) {
            refreshQueued.set(false)
            refreshAttempts.set(0)
            publish(ClipboardGuardState(options, ClipboardGuardStatus.FAILED), expected = revision.get())
            return
        }
        main.postDelayed({ if (refreshQueued.get()) enqueueRefresh() }, retryDelay(attempt))
    }

    private fun retryDelay(attempt: Int): Long =
        (REFRESH_RETRY_DELAY_MS shl (attempt - 1).coerceAtMost(4)).coerceAtMost(MAX_REFRESH_RETRY_DELAY_MS)

    private fun refresh() {
        lease = revision.get()
        session = null
        detachPlatform()
        notifications.cancel()
        clearRetiredCaptureState()
        // SharedPreferences can wait for its initial disk load; keep it off the IME thread.
        val (current, currentOptionsRevision) = preferences.snapshot()
        if (lease != revision.get()) return
        options = current
        optionsRevision = currentOptionsRevision
        if (closed.get() || !current.listening) {
            publish(ClipboardGuardState(current))
            return
        }
        observeDefaultIme()
        val defaultIme = isDefaultIme()
        if (lease != revision.get() || currentOptionsRevision != preferences.revision()) return
        if (!defaultIme) {
            publish(ClipboardGuardState(current, ClipboardGuardStatus.NOT_DEFAULT))
            return
        }
        if (!imeAttached.get()) {
            publish(ClipboardGuardState(current, ClipboardGuardStatus.UNAVAILABLE))
            return
        }
        val policy = newSession()
        session = policy
        policy.start(current)
        if (policy.state.status in setOf(ClipboardGuardStatus.WAITING, ClipboardGuardStatus.CLEARED)) {
            subscribeIfEligible(policy)
        }
        publish(policy.state)
    }

    private fun observeDefaultIme() {
        if (observingDefaultIme) return
        // Registration can reach the system before Binder reports failure.
        // Cleanup must own the observer before making that uncertain call.
        observingDefaultIme = true
        registerDefaultImeObserver(defaultImeObserver)
    }

    private fun subscribeIfEligible(policy: ClipboardGuardSession) {
        if (registration != null || !mayAccess()) return
        observeDefaultIme()
        if (!mayMonitor()) return
        val registeredRevision = lease
        registration = checkNotNull(clipboard).listen { queueEvent(registeredRevision) }
        // Recheck after registration to cover a change between baseline and subscription.
        policy.changed()
    }

    private fun queueEvent(registeredRevision: Long) {
        if (closed.get() || registeredRevision != revision.get()) return
        observedChanges.incrementAndGet()
        if (!eventQueued.compareAndSet(false, true)) return
        enqueueEvent(registeredRevision, attempt = 0)
    }

    private fun enqueueEvent(registeredRevision: Long, attempt: Int) {
        if (closed.get() || registeredRevision != revision.get()) {
            eventQueued.set(false)
            return
        }
        if (!enqueue {
            eventQueued.set(false)
            // A replacement registration may share this coalesced wake-up.
            if (lease == revision.get()) {
                if (!mayMonitor()) reconfigure() else {
                    session?.changed()
                    session?.let { publish(it.state) }
                }
            }
        }) {
            if (attempt < MAX_REFRESH_RETRIES) {
                main.postDelayed({ enqueueEvent(registeredRevision, attempt + 1) }, retryDelay(attempt + 1))
            } else {
                eventQueued.set(false)
                if (registeredRevision == revision.get()) reconfigure()
            }
        }
    }

    private fun newSession(): ClipboardGuardSession {
        val port = clipboard ?: createClipboard().also { clipboard = it }
        return ClipboardGuardSession(port, ::mayAccess, { UUID.randomUUID().toString() }, ::mayMonitor)
    }

    private fun clearRetiredCaptureState() {
        if (retiredCaptureStateCleared) return
        retiredCaptureStateCleared = true
        recoverable { context.deleteSharedPreferences(RETIRED_CAPTURE_PREFERENCES) }
        recoverable { notifications.clearRetiredCaptureNotification() }
    }

    private fun mayAccess(): Boolean = !closed.get() && options.listening && lease == revision.get() &&
        preferences.revision() == optionsRevision

    private fun mayMonitor(): Boolean = mayAccess() && imeAttached.get() && isDefaultIme()

    private fun publish(next: ClipboardGuardState, announce: Boolean = true, expected: Long = lease) {
        if (closed.get() || next.options != options || expected != revision.get()) return
        if (next.ticket != null && !mayAccess()) return
        if (next.ticket != null && !next.ticket.userRequested && !mayMonitor()) return
        val previous = state
        state = next
        if (next != previous) {
            if (announce && next.status in setOf(ClipboardGuardStatus.CHANGED, ClipboardGuardStatus.CLEARED, ClipboardGuardStatus.BLOCKED, ClipboardGuardStatus.FAILED)) {
                notifications.show(next)
            } else notifications.cancel()
        }
        main.post {
            if (!closed.get() && expected == revision.get() && state == next) {
                overlay.render(next, announce)
                listeners.forEach { it(next) }
            }
        }
    }

    private fun detachPlatform() {
        // A failed removal may leave the listener registered. Keep its handle for
        // cleanup and prevent another subscription until removal succeeds.
        val listener = recoverable {
            registration?.close()
            registration = null
        }
        val observer = recoverable {
            if (observingDefaultIme) {
                unregisterDefaultImeObserver(defaultImeObserver)
                observingDefaultIme = false
            }
        }
        check(listener.isSuccess && observer.isSuccess) { "Clipboard monitoring cleanup incomplete" }
    }

    private fun enqueue(action: () -> Unit): Boolean = synchronized(submissionLock) {
        if (closed.get()) return@synchronized false
        try {
            worker.execute {
                try {
                    action()
                } catch (failure: Throwable) {
                    lease = revision.incrementAndGet()
                    session = null
                    recoverable { detachPlatform() }
                    if (failure is InterruptedException) Thread.currentThread().interrupt()
                    if (failure is java.util.concurrent.CancellationException || failure !is RuntimeException) throw failure
                    publish(ClipboardGuardState(options, ClipboardGuardStatus.FAILED))
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        imeAttached.set(false)
        revision.incrementAndGet()
        settingsObserver.close()
        listeners.clear()
        main.post { overlay.close() }
        synchronized(submissionLock) {
            pendingAutomatic = null
            // This runtime owns the worker. Closed prevents further submissions;
            // remove obsolete queued work to reserve a slot for mandatory cleanup.
            // Cleanup still follows the running task, including late registrations.
            BoundedExecutors.cancelQueued(worker)
            val cleanup = Runnable {
                try {
                    // No later refresh can retry a transient platform failure after shutdown.
                    if (recoverable { detachPlatform() }.isFailure) recoverable { detachPlatform() }
                } finally {
                    notifications.cancel()
                }
            }
            try {
                worker.execute(cleanup)
            } catch (_: RejectedExecutionException) {
                // A caller may have already shut down an injected worker. Run
                // the platform cleanup directly so close() remains complete.
                cleanup.run()
            }
            worker.shutdown()
        }
    }

    private companion object {
        const val RETIRED_CAPTURE_PREFERENCES = "clipboard-capture"
        const val REFRESH_RETRY_DELAY_MS = 50L
        const val MAX_REFRESH_RETRIES = 6
        const val MAX_REFRESH_RETRY_DELAY_MS = 1_000L

        fun isSelectedIme(context: Context): Boolean = try {
            val selected = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            selected != null && ComponentName.unflattenFromString(selected) == ComponentName(context, ZeroInputService::class.java)
        } catch (_: RuntimeException) {
            false
        }
    }
}
