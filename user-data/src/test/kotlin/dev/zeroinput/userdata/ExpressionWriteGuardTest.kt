package dev.zeroinput.userdata

import dev.zeroinput.security.EncryptedStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ExpressionWriteGuardTest {
    @Test fun revokedHistoryWriteKeepsTheLastCommittedOrderAndCanBeRetriedByANewSession() {
        val store = StagingStore()
        val history = EmojiHistoryRepository(store)
        history.record("🌙")
        history.record("🌏")
        var current = true
        store.staged = { current = false }
        assertFalse(history.recordIfRevision("🌙", history.currentRevision()) { current })
        assertTrue(store.pending.all { it == 0.toByte() })
        assertEquals(2, store.commits)
        assertTrue(EmojiHistoryRepository(store).recent() == listOf("🌏", "🌙"))
        store.staged = {}
        history.record("🌙")
        assertTrue(history.recent() == listOf("🌙", "🌏"))
    }

    @Test fun revokedFavoriteAndEditLeaveThePublishedLibraryAndRevisionUnchanged() {
        val store = StagingStore()
        val library = PersonalExpressionRepository(store)
        val item = library.save(null, "(^_^)", "Greeting", "", "happy")
        val before = library.snapshot()
        var current = true
        store.staged = { current = false }
        val favorite = assertThrows(ExpressionException::class.java) {
            library.favorite(item.value, true, isCurrent = { current })
        }
        assertEquals(ExpressionFailure.CANCELLED, favorite.failure)
        assertTrue(store.pending.all { it == 0.toByte() })
        current = true
        val edit = assertThrows(ExpressionException::class.java) {
            library.save(item, "(^o^)", "Edited", "", "happy", isCurrent = { current })
        }
        assertEquals(ExpressionFailure.CANCELLED, edit.failure)
        assertTrue(store.pending.all { it == 0.toByte() })
        assertEquals(1, store.commits)
        assertTrue(library.snapshot() == before)
    }

    @Test fun clearingDuringStagingPreventsPublicationAndRejectsOlderQueuedHistory() {
        val store = StagingStore()
        val history = EmojiHistoryRepository(store)
        val old = history.currentRevision()
        val staged = CountDownLatch(1)
        val resume = CountDownLatch(1)
        store.staged = { staged.countDown(); check(resume.await(5, TimeUnit.SECONDS)) }
        val writer = FutureTask { history.recordIfRevision("🌏", old) }
        val clearer = FutureTask { history.clear() }
        Thread(writer).start()
        try {
            assertTrue(staged.await(5, TimeUnit.SECONDS))
            Thread(clearer).start()
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
            while (history.currentRevision() == old && System.nanoTime() < end) Thread.yield()
            assertNotEquals(old, history.currentRevision())
        } finally {
            resume.countDown()
        }
        clearer.get(5, TimeUnit.SECONDS)
        assertFalse(writer.get(5, TimeUnit.SECONDS))
        assertEquals(0, store.commits)
        assertTrue(store.deletedKey && store.pending.all { it == 0.toByte() })
        assertFalse(history.recordIfRevision("🌙", old))
        assertTrue(history.recent().isEmpty())
    }

    @Test fun pendingClearCannotExposeOldRowsOrAcceptWritesUnderItsNewRevision() {
        val history = EmojiHistoryRepository(StagingStore())
        history.record("🌏")
        val old = history.currentRevision()
        val clearer = FutureTask { history.clear() }
        var started = false
        var pending: List<String>? = null
        val rows = history.recent {
            if (!started) {
                started = true
                Thread(clearer).start()
                val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
                while (history.currentRevision() == old && System.nanoTime() < end) Thread.yield()
                assertNotEquals(old, history.currentRevision())
                // Reenter while we still hold the lock to deterministically run ahead of deletion.
                pending = history.recent()
                assertFalse(history.recordIfRevision("🌙", history.currentRevision()))
            }
            true
        }
        clearer.get(5, TimeUnit.SECONDS)
        assertTrue(pending?.isEmpty() == true)
        assertTrue(rows.isEmpty())
        history.record("🌙")
        assertTrue(history.recent() == listOf("🌙"))
    }

    @Test fun failedHistoryClearBlocksAccessUntilSuccessfulRetry() {
        val store = StagingStore()
        val history = EmojiHistoryRepository(store)
        history.record("🌏")
        store.failDelete = true
        assertThrows(java.io.IOException::class.java) { history.clear() }
        assertThrows(ExpressionException::class.java) { history.recent() }
        assertThrows(ExpressionException::class.java) { history.record("🌙") }
        store.failDelete = false
        history.clear()
        assertTrue(store.deletedKey && history.recent().isEmpty())
        history.record("🌙")
        assertTrue(history.recent() == listOf("🌙"))
    }

    private class StagingStore : EncryptedStore {
        private var saved: ByteArray? = null
        lateinit var pending: ByteArray
        var commits = 0
        var staged: () -> Unit = {}
        var deletedKey = false
        var failDelete = false

        override fun read() = saved?.copyOf()
        override fun write(plaintext: ByteArray) = writeGuarded(plaintext) {}
        override fun writeGuarded(plaintext: ByteArray, beforeCommit: () -> Unit) {
            pending = plaintext
            try {
                staged()
                beforeCommit()
                saved = plaintext.copyOf()
                commits++
            } finally {
                plaintext.fill(0)
            }
        }
        override fun delete(deleteKey: Boolean) {
            if (failDelete) throw java.io.IOException()
            deletedKey = deleteKey
            saved = null
        }
    }
}
