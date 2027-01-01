package dev.zeroinput.ime.clipboardguard

import android.content.Context
import android.os.Looper
import dev.zeroinput.ime.R
import dev.zeroinput.security.AuthenticationGrant
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ClipboardGuardRuntimeTest {
    @Test fun cancellingAManualCheckDropsOnlyThatTicketAndNeverReportsAnUnchangedBaseline() {
        for (newItem in listOf(false, true)) InspectionFixture(automatic = false).use { fixture ->
            fixture.selected = true
            fixture.stamp = 42L
            fixture.runtime.attachIme()
            fixture.drain()
            val callback = checkNotNull(fixture.changed)
            val replies = mutableListOf<ClipboardInspection>()
            fixture.runtime.inspectCurrent({ true }, { replies += it })
            fixture.drain()
            shadowOf(Looper.getMainLooper()).idle()
            val inspected = (replies.single() as ClipboardInspection.Completed).state
            val id = checkNotNull(inspected.ticket).id
            assertFalse(inspected.hasPendingChange)
            assertEquals(R.string.clipboard_guard_inspected, inspected.statusText())
            callback()
            fixture.drain()
            assertEquals(id, fixture.runtime.state.ticket?.id)
            assertFalse(fixture.runtime.state.hasPendingChange)
            if (newItem) {
                fixture.stamp = 43L
                callback()
            }
            fixture.runtime.dismissInspection(id)
            fixture.drain()
            callback()
            fixture.drain()
            val state = fixture.runtime.state
            assertEquals(newItem, state.hasPendingChange)
            if (newItem) {
                val ticket = checkNotNull(state.ticket)
                assertFalse(ticket.userRequested)
                assertEquals(43L, ticket.timestamp)
                fixture.runtime.dismissInspection(ticket.id)
                fixture.drain()
                assertEquals(state, fixture.runtime.state)
            } else {
                assertNull(state.ticket)
                assertEquals(ClipboardGuardStatus.WAITING, state.status)
            }
            val outcomes = mutableListOf<ClipboardClearResult>()
            fixture.runtime.clear(id, null, { true }) { outcomes += it }
            fixture.drain()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(ClipboardClearResult.EXPIRED), outcomes)
            assertEquals(0, fixture.clears)
        }
    }

    @Test fun theClearWorkerRejectsTheDeadlineEvenWhenThePageTimerIsAsleepAndRequiresAFreshGrant() {
        InspectionFixture(automatic = false).use { fixture ->
            fixture.preferences.options = fixture.preferences.options.copy(authenticate = true)
            fixture.drain()
            fixture.stamp = 101L
            fixture.runtime.inspectCurrent({ true }, {})
            fixture.drain()
            val ticket = checkNotNull(fixture.runtime.state.ticket)
            val replies = mutableListOf<ClipboardClearResult>()
            val stale = AuthenticationGrant.afterSuccessfulSystemAuthentication()
            ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(30))
            fixture.runtime.clear(ticket.id, stale, { true }) { replies += it }
            fixture.drain()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(ClipboardClearResult.EXPIRED), replies)
            assertEquals(0, fixture.clears)
            val fresh = AuthenticationGrant.afterSuccessfulSystemAuthentication()
            fixture.runtime.clear(ticket.id, fresh, { true }) { replies += it }
            fixture.drain()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(ClipboardClearResult.CLEARED, replies.last())
            assertEquals(1, fixture.clears)
        }
    }

    @Test fun aGrantExpiringDuringTheLastMetadataReadCannotClear() {
        InspectionFixture(automatic = false).use { fixture ->
            fixture.preferences.options = fixture.preferences.options.copy(authenticate = true)
            fixture.drain()
            fixture.stamp = 101L
            fixture.runtime.inspectCurrent({ true }, {})
            fixture.drain()
            val ticket = checkNotNull(fixture.runtime.state.ticket)
            val replies = mutableListOf<ClipboardClearResult>()
            val grant = AuthenticationGrant.afterSuccessfulSystemAuthentication()
            fixture.onRead = { ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(30)) }
            fixture.runtime.clear(ticket.id, grant, { true }) { replies += it }
            fixture.drain()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(ClipboardClearResult.EXPIRED), replies)
            assertEquals(0, fixture.clears)
        }
    }

    @Test fun aRejectedCheckCannotRepeatTheLastEmptyOrClearedResult() {
        for (stamp in listOf(null, 101L)) InspectionFixture().use { fixture ->
            fixture.stamp = stamp
            val replies = mutableListOf<ClipboardInspection>()
            fixture.runtime.inspectCurrent({ true }, { replies += it }, automatic = true)
            fixture.drain()
            shadowOf(Looper.getMainLooper()).idle()
            val expected = if (stamp == null) ClipboardGuardStatus.EMPTY else ClipboardGuardStatus.CLEARED
            assertEquals(expected, (replies.single() as ClipboardInspection.Completed).state.status)
            replies.clear()
            fixture.whileInspectionBlocked {
                assertFalse(fixture.runtime.inspectCurrent({ true }, { replies += it }))
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(listOf(ClipboardInspection.Busy), replies)
            }
            assertEquals(expected, fixture.runtime.state.status)
        }
    }

    @Test fun checksThatLoseFocusOrBecomeStaleBeforeDeliveryReturnNoStatusOrTicket() {
        for (loseFocus in listOf(false, true)) InspectionFixture(automatic = false).use { fixture ->
            val active = AtomicBoolean(true)
            val replies = mutableListOf<ClipboardInspection>()
            fixture.stamp = 101L
            fixture.runtime.inspectCurrent(active::get, { replies += it })
            fixture.drain()
            assertNotNull(fixture.runtime.state.ticket)
            if (loseFocus) active.set(false) else fixture.preferences.options = ClipboardGuardOptions()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(ClipboardInspection.Expired), replies)
            assertEquals(0, fixture.clears)
        }
    }

    @Test fun losingFocusBeforeAutomaticDispatchLeavesTheChangeForAnEligibleListenerOnly() {
        for (detach in listOf(false, true)) InspectionFixture().use { fixture ->
            fixture.selected = true
            fixture.runtime.attachIme()
            fixture.drain()
            val callback = checkNotNull(fixture.changed)
            val active = AtomicBoolean(true)
            val replies = mutableListOf<ClipboardInspection>()
            fixture.stamp = 101L
            var reads = 0
            fixture.onRead = { if (++reads == 2) active.set(false) }
            fixture.runtime.inspectCurrent(active::get, { replies += it }, automatic = true)
            fixture.drain()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(ClipboardInspection.Expired), replies)
            assertEquals(0, fixture.clears)
            if (detach) fixture.runtime.detachIme()
            repeat(2) {
                callback()
                fixture.drain()
            }
            assertEquals(if (detach) 0 else 1, fixture.clears)
        }
    }

    @Test fun aListenerCannotReplayAnAutomaticClearThatLostFocusAfterDispatch() {
        InspectionFixture().use { fixture ->
            fixture.selected = true
            fixture.runtime.attachIme()
            fixture.drain()
            fixture.stamp = 101L
            val callback = checkNotNull(fixture.changed)
            fixture.whileInspectionBlocked(duringClear = true) { callback() }
            callback()
            fixture.drain()
            assertEquals(1, fixture.clears)
            assertEquals(ClipboardGuardStatus.FAILED, fixture.runtime.state.status)
        }
    }

    @Test fun failedListenerRemovalRetainsTheHandleAndStaleCallbacksCannotAffectNewOperations() {
        InspectionFixture(automatic = false).use { fixture ->
            fixture.selected = true
            fixture.runtime.attachIme()
            fixture.drain()
            val stale = checkNotNull(fixture.changed)
            fixture.rejectRemoval = true
            fixture.runtime.retryMonitoring()
            fixture.drain()
            assertEquals(ClipboardGuardStatus.FAILED, fixture.runtime.state.status)
            assertEquals(1, fixture.subscriptions)
            assertSame(stale, fixture.changed)
            val initial = fixture.runtime.observationVersion()
            stale()
            fixture.drain()
            assertEquals(initial, fixture.runtime.observationVersion())
            fixture.rejectRemoval = false
            fixture.runtime.retryMonitoring()
            fixture.drain()
            assertEquals(1, fixture.removed)
            assertEquals(2, fixture.subscriptions)
            val recovered = checkNotNull(fixture.changed)
            assertNotSame(stale, recovered)
            val version = fixture.runtime.observationVersion()
            stale()
            assertEquals(version, fixture.runtime.observationVersion())
            recovered()
            fixture.drain()
            assertEquals(version + 1, fixture.runtime.observationVersion())
        }
    }

    @Test fun shutdownRetriesATransientListenerRemovalFailure() {
        val fixture = InspectionFixture(automatic = false)
        fixture.use {
            it.selected = true
            it.runtime.attachIme()
            it.drain()
            it.rejectNextRemoval = true
        }
        assertNull(fixture.changed)
        assertEquals(1, fixture.removed)
    }

    @Test fun foregroundRecoverySubscribesOnceAndHandlesTheNextCopy() {
        InspectionFixture(automatic = false).use { fixture ->
            fixture.selected = true
            fixture.onRead = { throw ClipboardAccessException(ClipboardAccessIssue.READ_DENIED) }
            fixture.runtime.attachIme()
            fixture.drain()
            assertEquals(ClipboardGuardStatus.BLOCKED, fixture.runtime.state.status)
            assertEquals(0, fixture.subscriptions)

            fixture.onRead = {}
            repeat(2) {
                fixture.runtime.inspectCurrent({ true }, {})
                fixture.drain()
                assertEquals(ClipboardGuardStatus.EMPTY, fixture.runtime.state.status)
                assertEquals(1, fixture.subscriptions)
            }
            fixture.stamp = 100L
            checkNotNull(fixture.changed).invoke()
            fixture.drain()
            assertEquals(ClipboardGuardStatus.CHANGED, fixture.runtime.state.status)
            assertFalse(checkNotNull(fixture.runtime.state.ticket).userRequested)
            assertEquals(0, fixture.clears)
        }
    }

    @Test fun recoveredManualCheckNeverGrantsBackgroundAccessOrClearsTheInspectedItem() {
        for (selected in listOf(false, true)) {
            InspectionFixture().use { fixture ->
                fixture.selected = selected
                fixture.onRead = { throw ClipboardAccessException(ClipboardAccessIssue.DEVICE_LOCKED) }
                fixture.runtime.attachIme()
                fixture.drain()
                fixture.onRead = {}
                fixture.stamp = 100L
                fixture.runtime.inspectCurrent({ true }, {})
                fixture.drain()
                assertTrue(checkNotNull(fixture.runtime.state.ticket).userRequested)
                assertEquals(if (selected) 1 else 0, fixture.subscriptions)
                assertEquals(0, fixture.clears)
            }
        }
    }

    @Test fun onlyTheNewestFocusCanInspectAfterThePreviousOwnerLeaves() {
        InspectionFixture().use { fixture ->
            fixture.stamp = 101L
            fixture.whileInspectionBlocked {
                val superseded = AtomicBoolean(true)
                fixture.runtime.inspectCurrent(superseded::get, {}, automatic = true)
                superseded.set(false)
                fixture.runtime.inspectCurrent({ true }, {}, automatic = true)
                fixture.runtime.protectAfterPrivateCopy { false }
            }
            assertEquals(1, fixture.clears)
            assertEquals(ClipboardGuardStatus.CLEARED, fixture.runtime.state.status)
            assertEquals(0, fixture.subscriptions)
        }
    }

    @Test fun aDeferredAutomaticCheckRequiresTheSameSettingsAndCurrentFocusBeforeReading() {
        for (disable in listOf(true, false)) {
            InspectionFixture().use { fixture ->
                fixture.stamp = 101L
                fixture.whileInspectionBlocked {
                    val active = AtomicBoolean(true)
                    fixture.runtime.inspectCurrent(active::get, {}, automatic = true)
                    if (disable) fixture.preferences.options = ClipboardGuardOptions() else active.set(false)
                }
                assertEquals(1, fixture.reads)
                assertEquals(0, fixture.clears)
            }
        }
    }

    @Test fun newFocusRechecksMetadataButDoesNotReplayAnUncertainClear() {
        InspectionFixture().use { fixture ->
            fixture.stamp = 101L
            fixture.whileInspectionBlocked(duringClear = true) {
                fixture.runtime.inspectCurrent({ true }, {}, automatic = true)
            }
            assertTrue(fixture.reads >= 3)
            assertEquals(1, fixture.clears)
            assertEquals(ClipboardGuardStatus.FAILED, fixture.runtime.state.status)
            // A missing metadata result can also mean that access was unavailable.
            for (stamp in listOf(null, 101L)) {
                fixture.stamp = stamp
                fixture.runtime.inspectCurrent({ true }, {}, automatic = true)
                fixture.drain()
                assertEquals(1, fixture.clears)
            }
            fixture.stamp = 102L
            fixture.runtime.inspectCurrent({ true }, {}, automatic = true)
            fixture.drain()
            assertEquals(2, fixture.clears)
            assertEquals(ClipboardGuardStatus.CLEARED, fixture.runtime.state.status)
        }
    }

    @Test fun changesDuringRegistrationConvergeToTheLastPolicyWithoutAnExtraWakeup() {
        val context: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val prefs = ClipboardGuardPreferences(context).apply { options = ClipboardGuardOptions(listening = true) }
        val entering = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val ready = CountDownLatch(1)
        val subscriptions = AtomicInteger()
        val clears = AtomicInteger()
        val worker = Executors.newSingleThreadExecutor()
        val port = object : SystemClipboardPort {
            override fun timestamp() = 1L
            override fun clear() { clears.incrementAndGet() }
            override fun listen(onChanged: () -> Unit): AutoCloseable {
                subscriptions.incrementAndGet()
                ready.countDown()
                return AutoCloseable { subscriptions.decrementAndGet() }
            }
        }
        val runtime = ClipboardGuardRuntime(context, prefs, { port }, { true }, worker,
            registerDefaultImeObserver = { entering.countDown(); check(resume.await(5, TimeUnit.SECONDS)) },
            unregisterDefaultImeObserver = {})
        try {
            assertTrue(entering.await(5, TimeUnit.SECONDS))
            runtime.attachIme()
            prefs.options = prefs.options.copy(authenticate = true, clearMode = ClipboardClearMode.CONFIRM)
            resume.countDown()
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(1, subscriptions.get())
            assertEquals(prefs.options, runtime.state.options)
            prefs.options = ClipboardGuardOptions()
            worker.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(0, subscriptions.get())
            assertEquals(0, clears.get())
            assertEquals(ClipboardGuardStatus.OFF, runtime.state.status)
        } finally {
            resume.countDown()
            runtime.close()
            prefs.close()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test fun registrationThatSucceedsBeforeThrowingIsStillUnregistered() {
        val context: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val preferences = ClipboardGuardPreferences(context).apply { options = ClipboardGuardOptions(listening = true) }
        val registered = AtomicInteger()
        val unregistered = AtomicInteger()
        val worker = Executors.newSingleThreadExecutor()
        val runtime = ClipboardGuardRuntime(context, preferences, isDefaultIme = { false }, worker = worker,
            registerDefaultImeObserver = { registered.incrementAndGet(); error("Uncertain Binder result") },
            unregisterDefaultImeObserver = { unregistered.incrementAndGet() })
        try {
            worker.submit {}.get(3, TimeUnit.SECONDS)
            assertEquals(1, registered.get())
            assertEquals(1, unregistered.get())
            assertEquals(ClipboardGuardStatus.FAILED, runtime.state.status)
        } finally {
            runtime.close()
            assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS))
        }
        assertEquals(1, unregistered.get())
    }

    @Test fun closeStillDetachesWhenTheWorkerWasAlreadyShutDown() {
        val context: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val preferences = ClipboardGuardPreferences(context).apply { options = ClipboardGuardOptions(listening = true) }
        val registered = AtomicInteger()
        val unregistered = AtomicInteger()
        val worker = Executors.newSingleThreadExecutor()
        val runtime = ClipboardGuardRuntime(context, preferences, isDefaultIme = { false }, worker = worker,
            registerDefaultImeObserver = { registered.incrementAndGet() },
            unregisterDefaultImeObserver = { unregistered.incrementAndGet() })
        worker.submit {}.get(3, TimeUnit.SECONDS)
        worker.shutdown()

        runtime.close()

        assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS))
        assertEquals(1, registered.get())
        assertEquals(1, unregistered.get())
    }

    private class InspectionFixture(automatic: Boolean = true) : AutoCloseable, SystemClipboardPort {
        private val context: Context = org.robolectric.RuntimeEnvironment.getApplication()
        val preferences = ClipboardGuardPreferences(context).apply {
            options = ClipboardGuardOptions(listening = true,
                clearMode = if (automatic) ClipboardClearMode.AUTOMATIC else ClipboardClearMode.CONFIRM)
        }
        private val worker = Executors.newSingleThreadExecutor()
        var selected = false
        var stamp: Long? = null
        var reads = 0
        var clears = 0
        var subscriptions = 0
        var removed = 0
        var rejectRemoval = false
        var rejectNextRemoval = false
        var changed: (() -> Unit)? = null
        var onRead: () -> Unit = {}
        private var onClear: () -> Unit = {}
        val runtime = ClipboardGuardRuntime(context, preferences, { this }, { selected }, worker,
            registerDefaultImeObserver = {}, unregisterDefaultImeObserver = {})

        init { drain() }

        override fun timestamp(): Long? {
            reads++
            onRead()
            return stamp
        }

        override fun clear() {
            clears++
            onClear()
            stamp = null
        }

        override fun listen(onChanged: () -> Unit): AutoCloseable {
            subscriptions++
            check(changed == null)
            changed = onChanged
            return AutoCloseable {
                if (rejectRemoval || rejectNextRemoval) {
                    rejectNextRemoval = false
                    error("Removal failed")
                }
                check(changed === onChanged)
                removed++
                changed = null
            }
        }

        fun whileInspectionBlocked(duringClear: Boolean = false, nextFocus: () -> Unit) {
            val active = AtomicBoolean(true)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val waitForReturn = {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            if (duringClear) onClear = { onClear = {}; waitForReturn(); error("Uncertain result") }
            else onRead = { onRead = {}; waitForReturn() }
            try {
                runtime.inspectCurrent(active::get, {}, automatic = true)
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                active.set(false)
                nextFocus()
            } finally { release.countDown() }
            drain()
        }

        fun drain() {
            // The finishing worker may enqueue one follow-up behind the first barrier.
            repeat(2) { worker.submit {}.get(5, TimeUnit.SECONDS) }
        }

        override fun close() {
            runtime.close()
            preferences.close()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
        }
    }
}
