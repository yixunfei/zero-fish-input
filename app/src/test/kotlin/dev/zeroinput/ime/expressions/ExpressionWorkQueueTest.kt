package dev.zeroinput.ime.expressions

import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.EmojiHistoryRepository
import dev.zeroinput.userdata.PersonalExpressionRepository
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ExpressionWorkQueueTest {
    private val worker = BoundedExecutors.singleThread("expression-test", 2)
    private val started = CountDownLatch(1)
    private val resume = CountDownLatch(1)
    private val historyStore = Store()
    private val libraryStore = Store()
    private val history = EmojiHistoryRepository(historyStore)
    private val library = PersonalExpressionRepository(libraryStore)
    private val generation = AtomicLong()
    private val notifications = AtomicInteger()
    private val failures = AtomicInteger()
    private val completed = AtomicInteger()
    private val queue = ExpressionWorkQueue(
        worker, { history }, { library },
        current = { token, expected -> token == 1L && expected == generation.get() },
        changed = { notifications.incrementAndGet() },
        finished = { _, _, failed -> (if (failed) failures else completed).incrementAndGet() },
    )

    @After fun stop() {
        resume.countDown()
        worker.shutdownNow()
        assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
    }

    @Test fun blockedFirstHistoryWritePreservesAllThreeCommitsAndOnlyTheFinalRefresh() {
        historyStore.staged = ::pause
        val obsolete = AtomicInteger()
        val displayed = mutableListOf<String>()
        val ready = CountDownLatch(1)
        record("😀")
        assertTrue(started.await(5, TimeUnit.SECONDS))
        assertTrue(queue.refresh { obsolete.incrementAndGet() })
        record("😃")
        assertTrue(queue.refresh { obsolete.incrementAndGet() })
        record("😄")
        assertTrue(queue.refresh { displayed.addAll(history.recent()); ready.countDown() })
        resume.countDown()
        assertTrue(ready.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("😄", "😃", "😀"), displayed)
        assertEquals(0, obsolete.get())
        assertEquals(3, completed.get())
        assertEquals(0, failures.get())
    }

    @Test fun consecutiveIndependentFavoritesCanShareTheSameDisplayedRevision() {
        val first = library.save(null, "(^_^)", "First", "", "happy")
        val second = library.save(null, "(^o^)", "Second", "", "happy")
        val deletion = library.generation()
        libraryStore.staged = ::pause
        queue.favorite(1L, first.value, true, first, deletion, 0L)
        assertTrue(started.await(5, TimeUnit.SECONDS))
        queue.favorite(1L, second.value, true, second, deletion, 0L)
        drain()
        assertEquals(listOf(first.value, second.value), library.read().favorites.toList())
        assertEquals(2, notifications.get())
        assertEquals(2, completed.get())
        assertEquals(0, failures.get())
    }

    @Test fun revocationDropsWaitingWritesAndRefreshAndStopsPublicationDuringStaging() {
        historyStore.staged = ::pause
        val refreshed = AtomicInteger()
        record("😀")
        assertTrue(started.await(5, TimeUnit.SECONDS))
        queue.favorite(1L, "😃", true, null, library.generation(), 0L)
        assertTrue(queue.refresh { refreshed.incrementAndGet() })
        generation.incrementAndGet()
        queue.invalidate()
        record("😄")
        drain()
        assertEquals(listOf("😄"), history.recent())
        assertTrue(library.read().favorites.isEmpty())
        assertEquals(1, completed.get())
        assertEquals(0, refreshed.get())
        assertEquals(0, failures.get())
    }

    @Test fun historyClearAndSessionChangeRejectWaitingWrites() {
        worker.execute(::pause)
        assertTrue(started.await(5, TimeUnit.SECONDS))
        record("😀")
        history.clear()
        queue.record(2L, "😄", history.currentRevision(), generation.get())
        drain()
        assertTrue(history.recent().isEmpty())
        assertEquals(0, completed.get())
    }

    @Test fun delayedRevocationCannotDiscardWritesSubmittedWithTheNewGeneration() {
        worker.execute(::pause)
        assertTrue(started.await(5, TimeUnit.SECONDS))
        record("😀")
        generation.incrementAndGet()
        record("😄")
        queue.invalidate()
        drain()
        assertEquals(listOf("😄"), history.recent())
        assertEquals(1, completed.get())
    }

    @Test fun failingWriteDoesNotStrandLaterWork() {
        historyStore.staged = {
            historyStore.staged = {}
            throw java.io.IOException()
        }
        record("😀")
        record("😄")
        drain()
        assertEquals(listOf("😄"), history.recent())
        assertEquals(1, completed.get())
        assertEquals(1, failures.get())
    }

    @Test fun saturationAndExecutorRejectionAreReportedWithoutDiscardingEarlierWrites() {
        worker.execute(::pause)
        assertTrue(started.await(5, TimeUnit.SECONDS))
        repeat(ExpressionWorkQueue.MAX_PENDING_WRITES) { record("😀") }
        record("😄")
        assertEquals(1, failures.get())
        drain()
        assertEquals(ExpressionWorkQueue.MAX_PENDING_WRITES, completed.get())
        assertEquals(listOf("😀"), history.recent())
        worker.shutdown()
        record("😃")
        assertEquals(2, failures.get())
        assertFalse(queue.refresh {})
    }

    private fun record(value: String) = queue.record(1L, value, history.currentRevision(), generation.get())

    private fun pause() {
        started.countDown()
        check(resume.await(5, TimeUnit.SECONDS))
    }

    private fun drain() {
        val done = CountDownLatch(1)
        assertTrue(queue.refresh { done.countDown() })
        resume.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        worker.submit {}.get(5, TimeUnit.SECONDS)
    }

    private class Store : EncryptedStore {
        private var saved: ByteArray? = null
        var staged: () -> Unit = {}
        override fun read() = saved?.copyOf()
        override fun write(plaintext: ByteArray) = writeGuarded(plaintext) {}
        override fun writeGuarded(plaintext: ByteArray, beforeCommit: () -> Unit) {
            staged()
            beforeCommit()
            saved = plaintext.copyOf()
        }
        override fun delete(deleteKey: Boolean) { saved = null }
    }
}
