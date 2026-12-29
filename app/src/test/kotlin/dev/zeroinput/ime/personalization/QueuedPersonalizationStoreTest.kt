package dev.zeroinput.ime.personalization

import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.PagedPersonalizationStore
import dev.zeroinput.engine.api.PersonalFrequencyLookup
import dev.zeroinput.engine.api.PersonalFrequencyStore
import dev.zeroinput.engine.api.PersonalSuggestion
import dev.zeroinput.engine.api.PersonalSuggestionPage
import dev.zeroinput.engine.api.PersonalizationStore
import dev.zeroinput.ime.concurrency.BoundedExecutors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class QueuedPersonalizationStoreTest {
    @Test fun legalFilterPagesStayReadableAfterPublicationAndShareKeysAcrossOffsets() {
        for (count in listOf(39_999, 40_000, 40_002, 60_000)) {
            val texts = (0 until count / 3).mapTo(HashSet()) { "fixture$it" }
            val entries = (0 until count - texts.size).mapTo(HashSet()) { "key$it" }
            val worker = TestExecutorService()
            val delegate = object : PagedPersonalizationStore, PersonalizationStore by FakeStore() {
                override fun suggestionPage(prefix: String, language: InputLanguage, offset: Int, limit: Int) =
                    PersonalSuggestionPage(dictionaryEditsApplied = true, suppressedDictionaryTexts = texts,
                        suppressedDictionaryEntries = entries)
            }
            QueuedPersonalizationStore(delegate, {}, worker).use { store ->
                var notifications = 0
                store.warmFrequencyLookup()
                worker.runNext()
                store.observeChanges { notifications++ }
                fun page(offset: Int) = store.suggestionPage("x", InputLanguage.CHINESE, offset, 8)
                for (offset in listOf(0, 8)) {
                    assertFalse(page(offset).ready)
                    worker.runNext()
                    assertTrue(page(offset).ready)
                }
                repeat(3) {
                    assertTrue(page(0).suppressedDictionaryEntries === entries)
                    assertTrue(page(8).suppressedDictionaryTexts === texts)
                }
                assertEquals(2, notifications)
                assertFalse(worker.hasTasks())
            }
        }
    }

    @Test fun oversizedFilterPageFailsClosedWithoutPublishingOrRepeatedlyEnqueueing() {
        val worker = TestExecutorService()
        val delegate = object : PagedPersonalizationStore, PersonalizationStore by FakeStore() {
            override fun suggestionPage(prefix: String, language: InputLanguage, offset: Int, limit: Int) =
                PersonalSuggestionPage(suppressedDictionaryEntries = (0..60_000).mapTo(HashSet()) { "key$it" })
        }
        QueuedPersonalizationStore(delegate, {}, worker).use { store ->
            store.warmFrequencyLookup()
            worker.runNext()
            var notifications = 0
            store.observeChanges { notifications++ }
            fun page() = store.suggestionPage("x", InputLanguage.CHINESE, 0, 8)
            assertFalse(page().ready)
            worker.runNext()
            repeat(3) {
                val failure = page()
                assertTrue(failure.editsUnproven)
                assertTrue(failure.suppressedDictionaryEntries.isEmpty())
            }
            assertFalse(worker.hasTasks())
            assertEquals(0, notifications)
            store.invalidatePreparedData()
            store.warmFrequencyLookup()
            worker.runNext()
            assertFalse(page().ready)
            assertTrue(worker.hasTasks())
        }
    }

    @Test fun revocationDuringAnExactLookupDiscardsTheResultEvenAfterImmediateWarmup() {
        for (operation in listOf("privacy", "dictionary", "clear", "close")) {
            val executor = TestExecutorService()
            lateinit var store: QueuedPersonalizationStore
            var revoke = true
            // Reusing the same lookup object rules out an identity-only check.
            val lookup = PersonalFrequencyLookup { words, _ ->
                val result = mapOf(words.single() to if (revoke) 7 else 1)
                if (revoke) {
                    revoke = false
                    when (operation) {
                        "privacy" -> store.invalidatePendingWrites()
                        "dictionary" -> store.invalidatePreparedData()
                        "clear" -> store.clear()
                        "close" -> store.close()
                    }
                    if (operation != "close") {
                        store.warmFrequencyLookup()
                        executor.runNext()
                    }
                }
                result
            }
            val delegate = object : FrequencyFakeStore() {
                override fun frequencyLookupSnapshot() = lookup
            }
            store = QueuedPersonalizationStore(delegate, {}, executor)
            store.use {
                store.warmFrequencyLookup()
                executor.runNext()
                fun read() = store.frequenciesFor(listOf("hello"), InputLanguage.ENGLISH)
                assertTrue(operation, read().isEmpty())
                assertFalse(revoke)
                if (operation == "close") assertTrue(read().isEmpty())
                else assertEquals(mapOf("hello" to 1), read())
                assertEquals(0, delegate.directFrequencyReads)
            }
        }
    }

    @Test fun revocationWhileSlicingACachedPageCannotReturnOldPersonalRows() {
        val executor = TestExecutorService()
        lateinit var store: QueuedPersonalizationStore
        val delegate = object : FrequencyFakeStore() {
            override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) =
                object : AbstractList<PersonalSuggestion>() {
                    override val size = 2
                    override fun get(index: Int): PersonalSuggestion {
                        store.invalidatePreparedData()
                        return PersonalSuggestion("fixture", "hello", 1)
                    }
                }
        }
        store = QueuedPersonalizationStore(delegate, {}, executor)
        store.use {
            store.warmFrequencyLookup()
            executor.runNext()
            fun page() = store.suggestionPage("hel", InputLanguage.ENGLISH, 0, 1)
            val pending = page()
            executor.runNext()
            val revoked = page()
            assertTrue(revoked.items.isEmpty())
            assertFalse(revoked.hasMore)
            assertTrue(revoked.revision > pending.revision)
            assertFalse(store.canSelectSuggestion(pending.revision))
        }
    }

    @Test fun cancellationOfACurrentWriteIsContainedOnTheWorkerWithoutPublishingASnapshot() {
        val executor = TestExecutorService()
        val delegate = object : FrequencyFakeStore() {
            override fun recordUseIfCurrent(id: String, current: () -> Boolean) {
                assertTrue(current())
                throw java.util.concurrent.CancellationException()
            }
        }
        QueuedPersonalizationStore(delegate, {}, executor).use { store ->
            store.recordUse("fixture", learningAllowed = true)
            executor.runNext() // preload
            executor.runNext() // cancelled write must not escape OptionalTask.run()
            assertEquals(1, delegate.snapshotReads)
            assertFalse(executor.hasTasks())
        }
    }

    @Test fun asyncClearFailureDegradesWithoutEscapingWhileDurableClearStillThrows() {
        val uncaught = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> uncaught += error }
        val executor = BoundedExecutors.singleThread("personalization-clear-containment", 8)
        val delegate = object : FrequencyFakeStore() {
            @Volatile var failClear = true
            override fun clear() {
                if (failClear) throw java.io.IOException("simulated clear failure")
            }
        }
        try {
            QueuedPersonalizationStore(delegate, { current -> current() }, executor).use { store ->
                store.clear()
                executor.submit { }.get(2, TimeUnit.SECONDS)
                assertFalse(store.canSelectSuggestion(Long.MAX_VALUE))
                assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())

                // Durable settings path must still receive the storage failure.
                val failure = org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                    store.clearAndAwait()
                }
                assertEquals("simulated clear failure", failure.message)

                // A later retry can still recover normally.
                delegate.failClear = false
                store.clearAndAwait()
                assertTrue(store.canSelectSuggestion(Long.MAX_VALUE))
            }
            assertTrue(uncaught.isEmpty())
        } finally {
            executor.shutdownNow()
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
    }

    @Test fun workerWriteCancellationInterruptionAndListenerCancellationStayContained() {
        val uncaught = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, error -> uncaught += error }
        val executor = BoundedExecutors.singleThread("personalization-task-containment", 16)
        val cancelledWrite = CountDownLatch(1)
        val interruptedWrite = CountDownLatch(1)
        val listenerCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val delegate = object : FrequencyFakeStore() {
            override fun learnIfCurrent(
                shortcut: String, value: String, language: InputLanguage, current: () -> Boolean,
            ) {
                if (value == "cancel") {
                    cancelledWrite.countDown()
                    throw java.util.concurrent.CancellationException()
                }
                interruptedWrite.countDown()
                throw InterruptedException("simulated interrupt")
            }
        }
        try {
            QueuedPersonalizationStore(delegate, {}, executor).use { store ->
                store.observeChanges {
                    listenerCalls.incrementAndGet()
                    throw java.util.concurrent.CancellationException()
                }.use {
                    store.warmFrequencyLookup()
                    executor.submit { }.get(2, TimeUnit.SECONDS)
                    assertTrue(listenerCalls.get() > 0)
                }

                store.learn("a", "cancel", InputLanguage.CHINESE, learningAllowed = true)
                store.learn("b", "interrupt", InputLanguage.CHINESE, learningAllowed = true)
                executor.submit { }.get(2, TimeUnit.SECONDS)
                assertEquals(0L, cancelledWrite.count)
                assertEquals(0L, interruptedWrite.count)
                assertTrue(uncaught.isEmpty())
            }
        } finally {
            executor.shutdownNow()
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
    }

    @Test fun clearingDuringUsagePublicationCancelsTheWriteAndStillRunsDeletion() {
        val executor = TestExecutorService()
        lateinit var store: QueuedPersonalizationStore
        var cleared = false
        val delegate = object : FrequencyFakeStore() {
            override fun recordUseIfCurrent(id: String, current: () -> Boolean) {
                assertTrue(current())
                store.clear()
                assertFalse(current())
                throw java.util.concurrent.CancellationException()
            }
            override fun clear() { cleared = true }
        }
        store = QueuedPersonalizationStore(delegate, {}, executor)
        store.use {
            store.recordUse("fixture", learningAllowed = true)
            executor.runNext() // preload
            executor.runNext() // cancelled usage
            assertEquals(1, delegate.snapshotReads)
            assertFalse(cleared)
            executor.runNext() // durable clear
            assertTrue(cleared)
            assertFalse(executor.hasTasks())
        }
    }

    @Test fun closingTheStoreReleasesTheCallerWaitingForAQueuedDeletion() {
        val worker = BoundedExecutors.singleThread("public-clear-test", 4) as ThreadPoolExecutor
        val blocker = CountDownLatch(1)
        val started = CountDownLatch(1)
        worker.submit { started.countDown(); blocker.await() }
        val store = QueuedPersonalizationStore(FakeStore(), preload = {}, executor = worker)
        val caller = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS))
            val result = caller.submit<Boolean> {
                try { store.clearAndAwait(); false } catch (_: java.util.concurrent.CancellationException) { true }
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (worker.queue.isEmpty() && System.nanoTime() < deadline) Thread.yield()
            assertFalse(worker.queue.isEmpty())
            store.close()
            assertTrue(result.get(2, TimeUnit.SECONDS))
        } finally { blocker.countDown(); store.close(); caller.shutdownNow() }
    }

    @Test fun `confirmation after deletion cannot enqueue learning or usage from an earlier generation`() {
        val delegate = FakeStore()
        val executor = TestExecutorService()
        QueuedPersonalizationStore(delegate, preload = {}, executor = executor).use { store ->
            val learn = store.prepareLearning("ni", "你", InputLanguage.CHINESE)
            val use = store.prepareUsageRecord("test")
            assertFalse(executor.hasTasks())
            store.clear()
            learn()
            use()
            executor.runNext()
            assertTrue(delegate.cleared)
            assertFalse(executor.hasTasks())
        }
    }

    @Test fun `cancelled preload is retryable without escaping the worker and fatal listener errors propagate`() {
        val executor = TestExecutorService()
        var cancel = true
        var preloadCalls = 0
        val store = QueuedPersonalizationStore(FakeStore(), preload = {
            preloadCalls++
            if (cancel) throw java.util.concurrent.CancellationException()
        }, executor = executor)
        try {
            store.warmFrequencyLookup()
            executor.runNext() // contained cancellation releases the preload stamp for retry
            assertEquals(1, preloadCalls)
            assertFalse(executor.hasTasks())
            cancel = false
            store.warmFrequencyLookup()
            assertTrue(executor.hasTasks())
            executor.runNext()
            assertEquals(2, preloadCalls)
            store.observeChanges { throw AssertionError("fixture") }.use {
                org.junit.Assert.assertThrows(AssertionError::class.java) { store.invalidatePreparedData() }
            }
        } finally { store.close() }
    }

    @Test fun `readiness and query completion notify once and closed registration receives nothing`() {
        val executor = TestExecutorService()
        val store = QueuedPersonalizationStore(FakeStore(), preload = {}, executor = executor)
        var changes = 0
        val registration = store.observeChanges { changes++ }
        store.suggestionPage("ni", InputLanguage.CHINESE, 0, 8)
        assertEquals(0, changes)
        executor.runNext()
        assertEquals(1, changes)
        store.suggestionPage("ni", InputLanguage.CHINESE, 0, 8)
        executor.runNext()
        assertEquals(2, changes)
        assertTrue(store.suggestionPage("ni", InputLanguage.CHINESE, 0, 8).items.isNotEmpty())
        assertEquals(2, changes)
        registration.close()
        store.invalidatePendingWrites()
        assertEquals(2, changes)
        store.close()
    }

    @Test fun `clear immediately invalidates a displayed page before its worker runs`() {
        val executor = TestExecutorService()
        val store = QueuedPersonalizationStore(FakeStore(), preload = {}, executor = executor)
        try {
            store.suggestionPage("ni", InputLanguage.CHINESE, 0, 8)
            executor.runNext()
            store.suggestionPage("ni", InputLanguage.CHINESE, 0, 8)
            executor.runNext()
            val displayed = store.suggestionPage("ni", InputLanguage.CHINESE, 0, 8)
            assertTrue(displayed.items.isNotEmpty())
            store.clear()
            val cleared = store.suggestionPage("ni", InputLanguage.CHINESE, 0, 8)
            assertTrue(cleared.ready)
            assertTrue(cleared.items.isEmpty())
            assertTrue(cleared.revision > displayed.revision)
        } finally { store.close() }
    }

    @Test
    fun `constructor does not read the delegate before personalization is requested`() {
        var preloadCalls = 0
        val executor = TestExecutorService()
        val store = QueuedPersonalizationStore(
            delegate = FakeStore(),
            preload = { preloadCalls += 1 },
            executor = executor,
        )
        try {
            assertEquals(0, preloadCalls)
            store.suggestionsFor("ni", InputLanguage.CHINESE, 3)
            executor.runNext()
            assertEquals(1, preloadCalls)
        } finally {
            store.close()
        }
    }

    @Test
    fun `suggestions stay non-blocking until preload completes`() {
        val delegate = FakeStore()
        val executor = TestExecutorService()
        val store = QueuedPersonalizationStore(delegate, preload = {}, executor = executor)
        try {
            assertEquals(emptyList<PersonalSuggestion>(), store.suggestionsFor("ni", InputLanguage.CHINESE, 3))

            executor.runNext()
            // Preload only makes the encrypted snapshot available.  The
            // first cache miss is queued separately so the caller still does
            // not execute the dictionary scan inline.
            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
            executor.runNext()
            assertEquals("你好", store.suggestionsFor("ni", InputLanguage.CHINESE, 3).single().text)
        } finally {
            store.close()
        }
    }

    @Test
    fun `learning runs on the personalization worker`() {
        val callerThread = Thread.currentThread().name
        val delegate = FakeStore()
        val store = QueuedPersonalizationStore(delegate, preload = {})
        try {
            store.learn("nihao", "你好", InputLanguage.CHINESE, learningAllowed = true)

            assertTrue(delegate.learned.await(2, TimeUnit.SECONDS))
            assertNotEquals(callerThread, delegate.learningThread)
        } finally {
            store.close()
        }
    }

    @Test
    fun `clear invalidates learning already queued before it`() {
        val delegate = FakeStore()
        val executor = TestExecutorService()
        val store = QueuedPersonalizationStore(delegate, preload = {}, executor = executor)
        try {
            store.learn("ni", "旧词", InputLanguage.CHINESE, learningAllowed = true)
            store.clear()

            // Preload, stale learn, and clear are FIFO on the worker.  The
            // stale write must be skipped even if it has not started yet.
            while (executor.hasTasks()) executor.runNext()

            assertTrue(delegate.cleared)
            assertTrue(delegate.learnedValues.isEmpty())
        } finally {
            store.close()
        }
    }

    @Test
    fun `privacy invalidation discards learning already queued`() {
        val delegate = FakeStore()
        val executor = TestExecutorService()
        val store = QueuedPersonalizationStore(delegate, preload = {}, executor = executor)
        try {
            store.learn("ni", "旧会话词组", InputLanguage.CHINESE, learningAllowed = true)

            store.invalidatePendingWrites()
            while (executor.hasTasks()) executor.runNext()

            assertTrue(delegate.learnedValues.isEmpty())
        } finally {
            store.close()
        }
    }

    @Test
    fun `invalidated preload can be retried by a later permitted session`() {
        var preloadCalls = 0
        val executor = TestExecutorService()
        val store = QueuedPersonalizationStore(
            delegate = FakeStore(),
            preload = { preloadCalls += 1 },
            executor = executor,
        )
        try {
            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
            store.invalidatePendingWrites()
            executor.runNext()

            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
            executor.runNext()

            // The invalidated preload is skipped before touching the
            // encrypted delegate; only the retried generation performs I/O.
            assertEquals(1, preloadCalls)
            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
            executor.runNext()
            assertEquals(1, store.suggestionsFor("ni", InputLanguage.CHINESE, 3).size)
        } finally {
            store.close()
        }
    }

    @Test
    fun `clear hides stale suggestions before the worker finishes`() {
        val delegate = FakeStore()
        val executor = TestExecutorService()
        val store = QueuedPersonalizationStore(delegate, preload = {}, executor = executor)
        try {
            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
            executor.runNext() // preload
            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
            executor.runNext() // query
            assertEquals(1, store.suggestionsFor("ni", InputLanguage.CHINESE, 3).size)

            store.clear()

            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
            executor.runNext() // clear
            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
            executor.runNext() // query after clear
            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
        } finally {
            store.close()
        }
    }

    @Test
    fun `failed clear blocks later preload until an explicit retry succeeds`() {
        val delegate = FakeStore().apply { failClear = true }
        val executor = TestExecutorService()
        val store = QueuedPersonalizationStore(delegate, preload = {}, executor = executor)
        try {
            store.clear()
            try {
                executor.runNext()
            } catch (_: IllegalStateException) {
                // The failed control operation must leave the store unavailable.
            }

            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
            assertFalse(executor.hasTasks())

            store.learn("ni", "你", InputLanguage.CHINESE, learningAllowed = true)
            assertFalse(executor.hasTasks())
            delegate.failClear = false
            store.clear()
            executor.runNext()
            assertTrue(delegate.cleared)
            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
            executor.runNext() // query against the successfully cleared delegate
            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
        } finally {
            store.close()
        }
    }

    @Test
    fun `rejected asynchronous clear reports failure and an explicit retry restores reads`() {
        val delegate = FakeStore()
        val executor = TestExecutorService().apply { rejectSubmissions = true }
        val store = QueuedPersonalizationStore(delegate, preload = {}, executor = executor)
        try {
            org.junit.Assert.assertThrows(java.util.concurrent.RejectedExecutionException::class.java) { store.clear() }
            assertFalse(delegate.cleared)
            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
            executor.rejectSubmissions = false
            store.clear()
            executor.runNext()
            assertTrue(delegate.cleared)
            store.suggestionsFor("ni", InputLanguage.CHINESE, 3)
            assertTrue(executor.hasTasks())
        } finally { store.close() }
    }

    @Test
    fun `durable clear still completes when the worker rejects a control task`() {
        val delegate = FakeStore()
        val executor = TestExecutorService().apply { rejectSubmissions = true }
        val store = QueuedPersonalizationStore(delegate, preload = {}, executor = executor)
        try {
            store.clearAndAwait()

            assertTrue(delegate.cleared)
            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
        } finally {
            store.close()
        }
    }

    @Test
    fun `privacy invalidation preserves a queued durable clear`() {
        val preloadStarted = CountDownLatch(1)
        val releasePreload = CountDownLatch(1)
        val executor = BoundedExecutors.singleThread("personalization-clear-test", 4) as ThreadPoolExecutor
        val delegate = FakeStore()
        val store = QueuedPersonalizationStore(
            delegate = delegate,
            preload = {
                preloadStarted.countDown()
                check(releasePreload.await(2, TimeUnit.SECONDS))
            },
            executor = executor,
        )
        var clearFailure: Throwable? = null
        val clearThread = Thread {
            try {
                store.clearAndAwait()
            } catch (error: Throwable) {
                clearFailure = error
            }
        }
        try {
            store.warmFrequencyLookup()
            assertTrue(preloadStarted.await(2, TimeUnit.SECONDS))

            clearThread.start()
            val queueDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (executor.queue.isEmpty() && System.nanoTime() < queueDeadline) Thread.yield()
            assertFalse(executor.queue.isEmpty())

            store.invalidatePendingWrites()
            releasePreload.countDown()
            clearThread.join(TimeUnit.SECONDS.toMillis(2))

            assertFalse(clearThread.isAlive)
            assertEquals(null, clearFailure)
            assertTrue(delegate.cleared)
        } finally {
            releasePreload.countDown()
            if (clearThread.isAlive) clearThread.join(TimeUnit.SECONDS.toMillis(2))
            store.close()
        }
    }

    @Test
    fun `completed suggestion query is visible to a later read without a UI callback`() {
        val executor = TestExecutorService()
        val store = QueuedPersonalizationStore(FakeStore(), preload = {}, executor = executor)
        try {
            store.suggestionsFor("ni", InputLanguage.CHINESE, 3)
            executor.runNext() // preload

            store.suggestionsFor("ni", InputLanguage.CHINESE, 3)
            executor.runNext() // query
            assertEquals(listOf("你好"), store.suggestionsFor("ni", InputLanguage.CHINESE, 3).map { it.text })
        } finally {
            store.close()
        }
    }

    @Test
    fun `stale query result is discarded after privacy invalidation`() {
        val delegate = FakeStore()
        val executor = TestExecutorService()
        val store = QueuedPersonalizationStore(delegate, preload = {}, executor = executor)
        try {
            store.suggestionsFor("ni", InputLanguage.CHINESE, 3)
            executor.runNext() // preload
            store.suggestionsFor("ni", InputLanguage.CHINESE, 3)
            store.invalidatePendingWrites()
            executor.runNext() // stale query

            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
            executor.runNext() // fresh preload
            assertTrue(store.suggestionsFor("ni", InputLanguage.CHINESE, 3).isEmpty())
            executor.runNext() // fresh query
            assertEquals(1, store.suggestionsFor("ni", InputLanguage.CHINESE, 3).size)
        } finally {
            store.close()
        }
    }

    @Test
    fun `frequency lookup is cold until the worker publishes one prepared snapshot`() {
        val executor = TestExecutorService()
        val delegate = FrequencyFakeStore()
        val store = QueuedPersonalizationStore(delegate, preload = {}, executor = executor)
        try {
            // Nothing is ready: the caller gets an empty answer and only a
            // preload is queued, never a delegate call on this thread.
            assertTrue(store.frequenciesFor(listOf("世界"), InputLanguage.CHINESE).isEmpty())
            executor.runNext() // preload
            // The complete snapshot is now ready; lookup is an in-memory
            // exact-value operation and does not enqueue another task.
            assertEquals(1, delegate.snapshotReads)
            assertEquals(mapOf("世界" to 7), store.frequenciesFor(listOf("世界"), InputLanguage.CHINESE))
            assertEquals(0, delegate.directFrequencyReads)
            assertFalse(executor.hasTasks())
        } finally {
            store.close()
        }
    }

    @Test
    fun `frequency warmup publishes an exact lookup without querying candidate prefixes`() {
        val executor = TestExecutorService()
        val delegate = FrequencyFakeStore()
        val store = QueuedPersonalizationStore(delegate, preload = {}, executor = executor)
        try {
            store.warmFrequencyLookup()
            executor.runNext()

            assertEquals(mapOf("世界" to 7), store.frequenciesFor(listOf("世界"), InputLanguage.CHINESE))
            assertEquals(0, delegate.suggestionReads)
        } finally {
            store.close()
        }
    }

    @Test
    fun `a successful write replaces the frequency snapshot after the current round`() {
        val executor = TestExecutorService()
        val delegate = MutableFrequencyStore()
        val store = QueuedPersonalizationStore(delegate, preload = {}, executor = executor)
        try {
            store.warmFrequencyLookup()
            executor.runNext() // preload
            assertEquals(mapOf("世界" to 7), store.frequenciesFor(listOf("世界"), InputLanguage.CHINESE))

            store.learn("shijie", "世界", InputLanguage.CHINESE, learningAllowed = true)
            // The current in-flight round retains its prepared snapshot.
            assertEquals(mapOf("世界" to 7), store.frequenciesFor(listOf("世界"), InputLanguage.CHINESE))
            executor.runNext() // learn + snapshot publication
            assertEquals(mapOf("世界" to 9), store.frequenciesFor(listOf("世界"), InputLanguage.CHINESE))
        } finally {
            store.close()
        }
    }

    @Test
    fun `successful learning publishes frequency only after its durable write completes`() {
        val executor = TestExecutorService()
        val delegate = MutableFrequencyStore()
        val store = QueuedPersonalizationStore(delegate, preload = {}, executor = executor)
        var changes = 0
        try {
            store.warmFrequencyLookup()
            executor.runNext() // preload
            store.observeChanges { changes++ }
            store.learn("shijie", "世界", InputLanguage.CHINESE, learningAllowed = true)
            assertEquals(mapOf("世界" to 7), store.frequenciesFor(listOf("世界"), InputLanguage.CHINESE))
            assertEquals(1, changes) // The current round observes the invalidation.
            executor.runNext() // learn + snapshot publication

            assertEquals(mapOf("世界" to 9), store.frequenciesFor(listOf("世界"), InputLanguage.CHINESE))
            assertEquals("A consumer that already refreshed must be notified again", 2, changes)
        } finally {
            store.close()
        }
    }

    @Test
    fun `a rejected learning task keeps the last usable frequency snapshot`() {
        val executor = TestExecutorService()
        val delegate = MutableFrequencyStore()
        val store = QueuedPersonalizationStore(delegate, preload = {}, executor = executor)
        try {
            store.warmFrequencyLookup()
            executor.runNext() // preload
            executor.rejectSubmissions = true
            store.learn("shijie", "世界", InputLanguage.CHINESE, learningAllowed = true)
            assertEquals(mapOf("世界" to 7), store.frequenciesFor(listOf("世界"), InputLanguage.CHINESE))
        } finally {
            store.close()
        }
    }

    @Test
    fun `prepared data invalidation preserves an accepted learning write`() {
        val executor = TestExecutorService()
        val delegate = MutableFrequencyStore()
        val store = QueuedPersonalizationStore(delegate, preload = {}, executor = executor)
        try {
            store.warmFrequencyLookup()
            executor.runNext() // preload
            assertEquals(mapOf("世界" to 7), store.frequenciesFor(listOf("世界"), InputLanguage.CHINESE))

            store.learn("shijie", "世界", InputLanguage.CHINESE, learningAllowed = true)
            store.invalidatePreparedData()

            assertTrue(store.frequenciesFor(listOf("世界"), InputLanguage.CHINESE).isEmpty())
            executor.runNext() // accepted learning write
            executor.runNext() // refreshed snapshot

            assertEquals(9, delegate.frequency)
            assertEquals(mapOf("世界" to 9), store.frequenciesFor(listOf("世界"), InputLanguage.CHINESE))
        } finally {
            store.close()
        }
    }

    @Test
    fun `privacy invalidation clears the prepared frequency snapshot`() {
        val delegate = MutableFrequencyStore()
        val executor = TestExecutorService()
        val store = QueuedPersonalizationStore(delegate, preload = {}, executor = executor)
        try {
            store.warmFrequencyLookup()
            executor.runNext() // preload
            assertEquals(mapOf("世界" to 7), store.frequenciesFor(listOf("世界"), InputLanguage.CHINESE))
            store.invalidatePendingWrites()
            assertTrue(store.frequenciesFor(listOf("世界"), InputLanguage.CHINESE).isEmpty())
            assertTrue(executor.hasTasks())
        } finally {
            store.close()
        }
    }

    private open class FrequencyFakeStore : PersonalFrequencyStore {
        var directFrequencyReads = 0
        var snapshotReads = 0
        var suggestionReads = 0

        override fun frequencyLookupSnapshot(): PersonalFrequencyLookup {
            snapshotReads += 1
            return PersonalFrequencyLookup { words, _ ->
                if ("世界" in words) mapOf("世界" to 7) else emptyMap()
            }
        }

        override fun frequenciesFor(words: List<String>, language: InputLanguage): Map<String, Int> {
            directFrequencyReads += 1
            return mapOf("世界" to 7)
        }

        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int): List<PersonalSuggestion> {
            suggestionReads++
            return emptyList()
        }

        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit

        override fun recordUse(id: String, learningAllowed: Boolean) = Unit

        override fun clear() = Unit
    }

    private class MutableFrequencyStore : FrequencyFakeStore() {
        var frequency = 7

        override fun frequencyLookupSnapshot(): PersonalFrequencyLookup {
            snapshotReads += 1
            val frequencySnapshot = frequency
            return PersonalFrequencyLookup { words, _ ->
                if ("世界" in words) mapOf("世界" to frequencySnapshot) else emptyMap()
            }
        }

        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) {
            frequency += 2
        }
    }

    private class FakeStore : PersonalizationStore {
        val learned = CountDownLatch(1)
        var learningThread: String? = null
        val learnedValues = mutableListOf<String>()
        var cleared = false
        var failClear = false

        override fun suggestionsFor(
            prefix: String,
            language: InputLanguage,
            limit: Int,
        ): List<PersonalSuggestion> = if (cleared) {
            emptyList()
        } else {
            listOf(PersonalSuggestion("id", "你好", 2))
        }

        override fun learn(
            shortcut: String,
            value: String,
            language: InputLanguage,
            learningAllowed: Boolean,
        ) {
            learningThread = Thread.currentThread().name
            learnedValues += value
            learned.countDown()
        }

        override fun recordUse(id: String, learningAllowed: Boolean) = Unit

        override fun clear() {
            if (failClear) error("clear failed")
            cleared = true
            learnedValues.clear()
        }

    }

    internal class TestExecutorService : AbstractExecutorService() {
        private val tasks = ArrayDeque<Runnable>()
        private var shutdown = false
        var rejectSubmissions = false

        override fun execute(command: Runnable) {
            check(!shutdown)
            if (rejectSubmissions) throw java.util.concurrent.RejectedExecutionException()
            tasks.addLast(command)
        }

        fun runNext() = tasks.removeFirst().run()

        fun hasTasks(): Boolean = tasks.isNotEmpty()

        override fun shutdown() {
            shutdown = true
        }

        override fun shutdownNow(): List<Runnable> {
            shutdown = true
            return buildList {
                while (tasks.isNotEmpty()) add(tasks.removeFirst())
            }
        }

        override fun isShutdown(): Boolean = shutdown

        override fun isTerminated(): Boolean = shutdown && tasks.isEmpty()

        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = isTerminated
    }
}
