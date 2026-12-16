package dev.zeroinput.ime

import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.core.privacy.PrivacyReason
import dev.zeroinput.ime.core.privacy.SessionPrivacy
import dev.zeroinput.ime.ui.InputEngineStatus
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class EditorEngineWarmupTest {
    @Test fun cancelledPreparationCannotBlockTheNextRetry() = withFixture {
        prepare = { throw java.util.concurrent.CancellationException() }
        start()
        worker.runNext()
        assertTrue(main.isEmpty())
        assertEquals(InputEngineStatus.FAILED, status())
        assertTrue(needsRequest(force = true))
        prepare = {}
        owner.request(current)
        finish()
        assertEquals(InputEngineStatus.READY, status())
        assertEquals(1, adoptions)
    }

    @Test fun failedPostExposesFailureAndTheNextRetryCanInstallANewEngine() = withFixture {
        rejectPost = true
        start()
        worker.runNext()
        assertEquals(1, engines.single().closes)
        assertTrue(main.isEmpty())
        assertFalse(needsRequest())
        assertEquals(InputEngineStatus.FAILED, status())
        assertTrue(needsRequest(force = true))
        rejectPost = false
        owner.request(current)
        finish()
        assertEquals(InputEngineStatus.READY, status())
        assertEquals(1, adoptions)
    }

    @Test fun finishedWorkerStillOwnsItsPostedAndInProgressHandoff() = withFixture {
        start()
        worker.runNext()
        assertFalse(needsRequest(force = true))
        before = { assertFalse(needsRequest(force = true)) }
        during = { assertFalse(needsRequest(force = true)) }
        main.removeFirst().run()
        assertEquals(InputEngineStatus.READY, status())
    }

    @Test fun repeatedKeysDoNotDuplicatePendingOrInstalledRequests() = withFixture {
        start()
        assertEquals(InputEngineStatus.PREPARING, status())
        repeat(20) { assertFalse(needsRequest(force = true)) }
        finish()
        assertEquals(1, adoptions)
        assertEquals(InputEngineStatus.READY, status())
        assertFalse(needsRequest(force = true))
        assertEquals(InputEngineStatus.PENDING_CONFIGURATION, status(configurationPending = true))
        current = current.copy(sessionToken = current.sessionToken + 1)
        assertEquals(InputEngineStatus.PREPARING, status())
        assertTrue(needsRequest())
    }

    @Test fun deferredEnglishHandoffDoesNotRestartTheWorkerOnEveryLetter() = withFixture {
        current = current.copy(language = InputLanguage.ENGLISH)
        start()
        worker.runNext()
        val word = InputSessionState(language = current.language, privacy = current.privacy,
            snapshot = EngineSnapshot("h", "h"), engineDescriptor = engines.single().descriptor)
        var invalidations = 0
        before = { invalidations++ }
        // The first letter arrived after preparation but before the main-thread delivery.
        transferable = false
        main.removeFirst().run()
        assertTrue(owner.retryWhenIdle)
        assertEquals(1, engines.single().closes)
        assertEquals(0, invalidations)

        repeat(20) { index ->
            val typed = "h" + "e".repeat(index)
            val state = word.copy(snapshot = EngineSnapshot(typed, typed))
            if (owner.needsRequest(state, force = index % 2 == 0)) {
                owner.request(current)
                finish()
            }
        }
        assertEquals(1, engines.size)
        assertEquals(0, invalidations)
        transferable = true
        start()
        finish()
        assertEquals(2, engines.size)
        assertEquals(1, invalidations)
        assertFalse(owner.retryWhenIdle)
        assertFalse(needsRequest())
    }

    @Test fun nontransferableCompositionDefersEvenBeforeTheFirstRequest() = withFixture {
        val composing = InputSessionState(privacy = current.privacy,
            snapshot = EngineSnapshot("ni", "ni", canUndoSelection = true))
        transferable = false
        assertFalse(owner.needsRequest(composing, force = true))
        assertTrue(owner.retryWhenIdle)
        transferable = true
        start()
        finish()
        assertEquals(InputEngineStatus.READY, status())
    }

    @Test fun failedRestorationWaitsForIdleButPlainPinyinCanStillStartPreparation() = withFixture {
        val composing = InputSessionState(privacy = current.privacy, snapshot = EngineSnapshot("ni", "ni"))
        assertTrue(owner.needsRequest(composing, force = false))
        accept = false
        owner.request(current)
        finish()
        assertTrue(owner.retryWhenIdle)
        assertFalse(owner.needsRequest(composing, force = true))
        assertTrue(needsRequest())
    }

    @Test fun replacementPackWaitsForTheCurrentWordAndDoesNotStartWorkOnEveryKey() = withFixture {
        current = current.copy(languagePackKey = "fixture@1", languagePackRevision = 1)
        start()
        finish()
        assertFalse(needsRequest(force = true))
        current = current.copy(languagePackRevision = 2)
        val composing = InputSessionState(languagePackKey = current.languagePackKey, privacy = current.privacy,
            snapshot = EngineSnapshot(rawInput = "ni", composition = "ni"), engineDescriptor = engines.single().descriptor)
        repeat(10) { assertFalse(owner.needsRequest(composing, force = true)) }
        assertTrue(owner.retryWhenIdle)
        assertTrue(worker.tasks.isEmpty())
        assertEquals(1, adoptions)
        start()
        finish()
        assertEquals(2, adoptions)
        assertFalse(owner.retryWhenIdle)
        assertFalse(needsRequest())
    }

    @Test fun packReplacementDisposesAnAlreadyPostedResultForTheSameKey() = withFixture {
        current = current.copy(languagePackKey = "fixture@1", languagePackRevision = 1)
        start()
        worker.runNext()
        current = current.copy(languagePackRevision = 2)
        main.removeFirst().run()
        assertEquals(0, adoptions)
        assertEquals(1, engines.single().closes)
        start()
        finish()
        assertEquals(1, adoptions)
        assertFalse(needsRequest())
    }

    @Test fun replacingTheEngineInvalidatesReadinessEvenWhenTheLanguageQuicklyReturns() = withFixture {
        start()
        finish()
        current = current.copy(language = InputLanguage.ENGLISH)
        start()
        assertEquals(InputEngineStatus.HIDDEN, status())
        current = current.copy(language = InputLanguage.CHINESE)
        assertEquals(InputEngineStatus.PREPARING, status())
        assertTrue(needsRequest())
        finish()
        assertEquals(1, adoptions)
        start()
        finish()
        assertEquals(InputEngineStatus.READY, status())
        assertEquals(2, adoptions)
    }

    @Test fun workerRejectionOnlyFailsTheRequestThatWasRejected() = withFixture {
        worker.reject = true
        start()
        main.removeFirst().run()
        assertEquals(InputEngineStatus.FAILED, status())
        assertFalse(needsRequest())
        assertTrue(needsRequest(force = true))
        current = current.copy(chineseOptions = ChineseInputOptions(keyboardLayout = ChineseKeyboardLayout.NINE_KEY))
        assertEquals(InputEngineStatus.PREPARING, status())
        assertTrue(needsRequest())
        worker.reject = false
        start()
        finish()
        assertEquals(InputEngineStatus.READY, status())
    }

    @Test fun postedFailureCannotPublishAfterTheEditorChanges() = withFixture {
        worker.reject = true
        start()
        current = current.copy(sessionToken = 2)
        main.removeFirst().run()
        assertEquals(listOf(false), renders)
        assertEquals(InputEngineStatus.PREPARING, status())
        assertTrue(needsRequest())
    }

    @Test fun privacyRevocationDisposesTheQueuedEngineAndDoesNotPrepareAnother() = withFixture {
        start()
        worker.runNext()
        val stale = main.single()
        current = current.copy(privacy = SessionPrivacy(true, false, false, PrivacyReason.PASSWORD_FIELD))
        assertFalse(needsRequest(force = true))
        assertEquals(1, engines.single().closes)
        assertTrue(main.isEmpty())
        owner.request(current)
        stale.run()
        assertEquals(1, engines.single().closes)
        assertTrue(worker.tasks.isEmpty())
        assertEquals(0, adoptions)
        assertEquals(InputEngineStatus.HIDDEN, status())
    }

    @Test fun losingTheConnectionBeforeTransferLeavesTheCurrentEngineAlone() = withFixture {
        start()
        before = { connected = false }
        finish()
        assertEquals(0, adoptions)
        assertTrue(owner.retryWhenIdle)
        assertEquals(1, engines.single().closes)
        assertTrue(needsRequest())
        assertEquals(InputEngineStatus.PREPARING, status())
    }

    @Test fun cancellationDuringAdoptionCannotMarkTheSameSessionReady() = withFixture {
        start()
        during = { owner.cancel() }
        finish()
        assertEquals(1, adoptions)
        assertFalse(renders.contains(true))
        assertEquals(InputEngineStatus.PREPARING, status())
        assertTrue(needsRequest())
    }

    @Test fun reentrantReplacementHasItsOwnTicketEvenForTheSameSettings() = withFixture {
        start()
        before = {
            before = {}
            owner.cancel()
            start()
        }
        finish()
        assertEquals(0, adoptions)
        assertEquals(1, engines.single().closes)
        assertFalse(needsRequest())
        finish()
        assertEquals(1, adoptions)
        assertEquals(InputEngineStatus.READY, status())
    }

    @Test fun isolatedEditingAndNontransferableCompositionDeferWithoutLeakingEngines() = withFixture {
        connected = false
        start()
        finish()
        assertEquals(0, adoptions)
        assertTrue(owner.retryWhenIdle)
        connected = true
        accept = false
        start()
        finish()
        assertTrue(owner.retryWhenIdle)
        assertTrue(engines.all { it.closes == 1 })
        accept = true
        start()
        finish()
        assertFalse(owner.retryWhenIdle)
        assertEquals(InputEngineStatus.READY, status())
    }

    @Test fun switchingEditorsReleasesTheQueuedEngineBeforeAnotherWorkerRuns() = withFixture {
        for (cancel in listOf(true, false)) {
            start()
            worker.runNext()
            val old = engines.last()
            val stale = main.single()
            if (cancel) owner.cancel()
            current = current.copy(sessionToken = current.sessionToken + 1)
            start()
            assertEquals(1, old.closes)
            assertTrue(main.isEmpty())
            worker.runNext()
            val count = adoptions
            stale.run()
            assertEquals(count, adoptions)
            assertEquals(0, engines.last().closes)
            main.removeFirst().run()
            assertEquals(count + 1, adoptions)
            assertEquals(1, old.closes)
            owner.cancel()
        }
    }

    @Test fun removingTheOldCallbackCannotReplaceARequestStartedDuringRemoval() = withFixture {
        start()
        worker.runNext()
        current = current.copy(sessionToken = 2)
        removing = {
            removing = {}
            current = current.copy(sessionToken = 3)
            start()
        }
        start()
        assertEquals(1, engines.single().closes)
        assertEquals(1, worker.tasks.size)
        finish()
        assertEquals(1, adoptions)
        assertEquals(InputEngineStatus.READY, status())
    }

    @Test fun destructionRemovesDeliveryAndClosesTheOrphanExactlyOnce() = withFixture {
        start()
        worker.runNext()
        val removed = main.single()
        owner.close()
        assertTrue(main.isEmpty())
        removed.run()
        assertEquals(1, engines.single().closes)
        assertEquals(0, adoptions)
        assertFalse(needsRequest(force = true))
    }

    private fun withFixture(test: Fixture.() -> Unit) = Fixture().let { fixture ->
        fixture.owner.use { fixture.test() }
    }

    private class Fixture {
        val main = ArrayDeque<Runnable>()
        val worker = ManualExecutor()
        val engines = mutableListOf<TrackingEngine>()
        val renders = mutableListOf<Boolean>()
        var current = EngineWarmupRequest(1, InputLanguage.CHINESE, null, null, InputSessionState().privacy)
        var connected = true
        var transferable = true
        var rejectPost = false
        var prepare: () -> Unit = {}
        var accept = true
        var before: () -> Unit = {}
        var removing: () -> Unit = {}
        var during: () -> Unit = {}
        var adoptions = 0
        private val descriptor = TrackingEngine().descriptor
        private val state get() = InputSessionState(
            language = current.language, privacy = current.privacy, engineDescriptor = descriptor,
            languagePackKey = current.languagePackKey,
        )
        val owner = EditorEngineWarmup(
            worker, prepare = { prepare(); TrackingEngine().also(engines::add) },
            post = { if (!rejectPost) main.addLast(it); !rejectPost }, removePosted = { main.remove(it); removing() },
            matches = { it == current }, canAdopt = { connected && transferable }, beforeAdoption = { before() },
            adopt = { adoptions++; during(); accept }, render = { renders.add(it) },
        )
        fun needsRequest(force: Boolean = false) = owner.needsRequest(state, force)
        fun status(configurationPending: Boolean = false) = owner.status(state, configurationPending, nativeFailed = false)
        fun start() {
            assertTrue(needsRequest())
            owner.request(current)
        }
        fun finish() {
            worker.runNext()
            main.removeFirst().run()
        }
    }

    private class ManualExecutor : AbstractExecutorService() {
        val tasks = ArrayDeque<Runnable>()
        var reject = false
        override fun execute(command: Runnable) {
            if (reject) throw RejectedExecutionException()
            tasks.addLast(command)
        }
        fun runNext() = tasks.removeFirst().run()
        override fun shutdown() = Unit
        override fun shutdownNow() = mutableListOf<Runnable>()
        override fun isShutdown() = false
        override fun isTerminated() = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    private class TrackingEngine : InputEngine {
        var closes = 0
        override val descriptor = EngineDescriptor("fixture", "Fixture", "1", setOf(InputLanguage.CHINESE))
        override val snapshot = EngineSnapshot.Empty
        override fun start(context: EditorContext) = snapshot
        override fun handle(key: EngineKey) = EngineUpdate(snapshot, consumed = false)
        override fun selectCandidate(index: Int) = EngineUpdate(snapshot, consumed = false)
        override fun changePage(direction: PageDirection) = EngineUpdate(snapshot, consumed = false)
        override fun reset() = snapshot
        override fun close() { closes++ }
    }
}
