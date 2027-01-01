package dev.zeroinput.userdata

import dev.zeroinput.security.EncryptedStore
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

class DictionaryEditRepositoryTest {
    private val original = DictionaryWord("公开测试", "gong kai ce shi", 20)
    private val entry = DictionaryEdit("builtin_jichu", original, original.copy(weight = 42))

    @Test fun failedResetInvalidatesOpenFormsWithoutReportingPublication() {
        val store = MemoryStore()
        val repository = DictionaryEditRepository(store)
        repository.save(entry)
        val previous = repository.displayed(listOf(entry.dictionaryId)).getValue(entry.dictionaryId)
        val invalidations = mutableListOf<Long>()
        var publications = 0
        repository.onPublished = { publications++ }
        repository.onInvalidated = { invalidations += repository.generation() }
        store.failWrite = true
        assertThrows(IOException::class.java) { repository.reset(entry.dictionaryId, previous.resetTarget) }
        assertEquals(0, publications)
        assertEquals(listOf(previous.generation + 1), invalidations)
        assertEquals(listOf(entry), repository.read().entries)
        store.failWrite = false
        val changed = entry.copy(replacement = original.copy(weight = 7))
        assertThrows(CancellationException::class.java) { repository.save(changed, previous.generation, entry) }
        val current = repository.displayed(listOf(entry.dictionaryId)).getValue(entry.dictionaryId)
        repository.save(changed, current.generation, entry)
        assertEquals(listOf(changed), repository.read().entries)
        assertEquals(1, publications)
        assertEquals(1, invalidations.size)
    }

    @Test fun nameValidationMatchesTheRepositoryAndFailuresKeepTheDisplayedNameEditable() {
        val store = MemoryStore()
        val repository = DictionaryEditRepository(store)
        val id = entry.dictionaryId
        for (invalid in listOf(" ", "a\u0000b", "工作👩‍💻", "x\uFFFD", "x\uD800", "x".repeat(161))) {
            assertFalse(DictionaryEdits.isValidName(invalid))
            assertThrows(IllegalArgumentException::class.java) { repository.rename(id, invalid) }
        }
        val name = "𠮷".repeat(80)
        assertTrue(DictionaryEdits.isValidName(name))
        val start = repository.generation()
        store.failWrite = true
        assertThrows(IOException::class.java) { repository.rename(id, "Fixture", start) }
        store.failWrite = false
        repository.rename(id, name, start)
        assertTrue(repository.read().names[id] == name)
        assertEquals(1, store.commits)
    }

    @Test fun aNewEditCannotSilentlyReplaceAnExistingChangeOrTombstone() {
        val store = MemoryStore()
        val repository = DictionaryEditRepository(store)
        val deleted = entry.copy(replacement = null)
        repository.save(deleted)
        assertThrows(IllegalArgumentException::class.java) { repository.save(entry) }
        assertThrows(IllegalArgumentException::class.java) { repository.save(entry.copy(original = null)) }
        assertTrue(repository.read().entries == listOf(deleted))
        assertEquals(1, store.commits)
    }

    @Test fun changingAnAdditionCannotRecreateItAfterAnotherEditorRemovedIt() {
        val store = MemoryStore()
        val repository = DictionaryEditRepository(store)
        val old = entry.copy(original = null)
        repository.save(old)
        repository.undo(old)
        val changed = old.copy(replacement = original.copy(text = "测试"))
        assertThrows(IllegalStateException::class.java) { repository.save(changed, displayed = old) }
        assertTrue(repository.read().entries.isEmpty())
        assertEquals(2, store.commits)
    }

    @Test fun renamingFromThePublicTitleCannotOverwriteANewerLocalName() {
        val repository = DictionaryEditRepository(MemoryStore())
        repository.rename(entry.dictionaryId, "First")
        assertThrows(IllegalStateException::class.java) { repository.rename(entry.dictionaryId, "Late") }
        assertTrue(repository.read().names[entry.dictionaryId] == "First")
        repository.rename(entry.dictionaryId, "Second", displayedName = "First")
        assertThrows(IllegalStateException::class.java) {
            repository.rename(entry.dictionaryId, "Late", displayedName = "First")
        }
        assertTrue(repository.read().names[entry.dictionaryId] == "Second")
    }

    @Test fun aWeightChangeInvalidatesOldSavesDeletesAndUndoWithoutBlockingOtherEntries() {
        val store = MemoryStore()
        val repository = DictionaryEditRepository(store)
        repository.save(entry)
        val other = entry.copy(dictionaryId = "other")
        repository.save(other)
        val changed = entry.copy(replacement = original.copy(weight = 95))
        repository.save(changed, displayed = entry)
        var published = 0
        repository.onPublished = { published++ }
        assertThrows(IllegalStateException::class.java) { repository.save(entry, displayed = entry) }
        assertThrows(IllegalStateException::class.java) {
            repository.save(entry.copy(replacement = null), displayed = entry)
        }
        assertThrows(IllegalStateException::class.java) { repository.undo(entry) }
        assertEquals(0, published)
        assertEquals(3, store.commits)
        repository.undo(other)
        assertTrue(repository.read().entries == listOf(changed))
        assertEquals(1, published)
    }

    @Test fun movingAnAdditionOntoAnExistingKeyPreservesBothRows() {
        val repository = DictionaryEditRepository(MemoryStore())
        val added = entry.copy(original = null, replacement = original.copy(text = "新词"))
        repository.save(entry)
        repository.save(added)
        assertThrows(IllegalArgumentException::class.java) {
            repository.save(added.copy(replacement = original), displayed = added)
        }
        assertTrue(repository.read().entries == listOf(entry, added))
    }

    @Test fun oversizedEditsAreRejectedBeforeWritingTheEncryptedStore() {
        val reading = List(85) { "abcdefghijk" }.joinToString(" ")
        val entries = (0 until 2000).map { index ->
            val word = DictionaryWord((index.toString() + "词".repeat(256)).take(256), reading, 1)
            DictionaryEdit("fixture", word, word.copy(weight = 2))
        }
        assertThrows(IllegalArgumentException::class.java) { DictionaryEditFormat.encode(DictionaryEdits(entries = entries)) }
    }

    @Test fun editsNamesAndTombstonesRoundTripAndBuffersAreCleared() {
        val store = MemoryStore()
        val repository = DictionaryEditRepository(store)
        repository.save(entry)
        repository.rename(entry.dictionaryId, "Fixture")
        assertEquals(listOf(entry), repository.read().entries)
        assertEquals("Fixture", repository.read().names[entry.dictionaryId])
        val removed = entry.copy(replacement = null)
        repository.save(removed, displayed = entry)
        assertNull(repository.read().entries.single().replacement)
        assertTrue(requireNotNull(store.lastRead).all { it == 0.toByte() })
        assertTrue(requireNotNull(store.lastWrite).all { it == 0.toByte() })
        repository.undo(removed)
        assertTrue(repository.read().entries.isEmpty())
    }

    @Test fun resetRevokesOldSavesAndPreservesOtherDictionaries() {
        val repository = DictionaryEditRepository(MemoryStore())
        repository.save(entry)
        val other = entry.copy(dictionaryId = "ice_fixture")
        repository.save(other)
        val generation = repository.generation()
        repository.reset(entry.dictionaryId)
        assertThrows(CancellationException::class.java) { repository.save(entry, generation) }
        assertEquals(listOf(other), repository.read().entries)
    }

    @Test fun failedPersistencePreservesPreviousDataAndFailedClearBlocksReads() {
        val store = MemoryStore()
        val repository = DictionaryEditRepository(store)
        repository.save(entry)
        store.failWrite = true
        assertThrows(IOException::class.java) { repository.save(entry.copy(replacement = null), displayed = entry) }
        assertEquals(listOf(entry), repository.read().entries)
        assertTrue(requireNotNull(store.lastWrite).all { it == 0.toByte() })
        store.failDelete = true
        assertThrows(IOException::class.java) { repository.clear() }
        assertThrows(IllegalStateException::class.java) { repository.read() }
        store.failDelete = false
        repository.clear()
        assertTrue(store.deletedKey)
        assertEquals(DictionaryEdits(), repository.read())
    }

    @Test fun truncatedTrailingMalformedAndDuplicatePayloadsAreRejected() {
        val bytes = DictionaryEditFormat.encode(DictionaryEdits(entries = listOf(entry)))
        for (length in bytes.indices) assertThrows(Exception::class.java) { DictionaryEditFormat.decode(bytes.copyOf(length)) }
        assertThrows(IllegalArgumentException::class.java) { DictionaryEditFormat.decode(bytes + 0) }
        assertThrows(IllegalArgumentException::class.java) { DictionaryEditFormat.encode(DictionaryEdits(entries = listOf(entry, entry))) }
        for (word in listOf("\uD800", "a\u202Eb", "x".repeat(257))) {
            assertThrows(IllegalArgumentException::class.java) { DictionaryWord(word, "a", 1) }
        }
        assertThrows(IllegalArgumentException::class.java) { DictionaryWord("word", "../../", 1) }
        assertThrows(IllegalArgumentException::class.java) { DictionaryEditFormat.decode(ByteArray(DictionaryEditLimits.BYTES + 1)) }
    }

    @Test fun cancellationDuringReadPreventsPublication() {
        val store = MemoryStore()
        val repository = DictionaryEditRepository(store)
        repository.save(entry)
        var current = true
        store.onRead = { current = false }
        assertThrows(CancellationException::class.java) { repository.rename(entry.dictionaryId, "Other", isCurrent = { current }) }
        assertTrue(repository.read().names.isEmpty())
    }

    @Test fun cancelledRenameSaveAndUndoLeaveTheLastCommittedEditsIntact() {
        val store = MemoryStore()
        val repository = DictionaryEditRepository(store)
        repository.save(entry)
        val before = repository.read()
        var published = 0
        repository.onPublished = { published++ }
        fun cancelWhileStaged(operation: (() -> Boolean) -> Unit) {
            var active = true
            store.onWrite = { active = false }
            assertThrows(CancellationException::class.java) { operation { active } }
            assertTrue(requireNotNull(store.lastWrite).all { it == 0.toByte() })
            assertTrue(DictionaryEditRepository(store).read() == before)
            assertEquals(0, published)
        }
        cancelWhileStaged { repository.rename(entry.dictionaryId, "Other", isCurrent = it) }
        cancelWhileStaged { repository.save(entry.copy(replacement = null), displayed = entry, isCurrent = it) }
        cancelWhileStaged { repository.undo(entry, isCurrent = it) }
        store.onWrite = {}
        repository.undo(entry)
        assertTrue(repository.read().entries.isEmpty())
        assertEquals(1, published)
    }

    @Test fun cancellationDuringReplacementOrResetKeepsTheAdditionAndAllowsFreshOperations() {
        val store = MemoryStore()
        val repository = DictionaryEditRepository(store)
        val old = entry.copy(original = null)
        val changed = old.copy(replacement = original.copy(text = "测试"))
        repository.save(old)
        var active = true
        store.onWrite = { active = false }
        assertThrows(CancellationException::class.java) { repository.save(changed, displayed = old) { active } }
        val expected = repository.generation()
        active = true
        assertThrows(CancellationException::class.java) { repository.reset(entry.dictionaryId) { active } }
        assertTrue(repository.read().entries == listOf(old))
        assertEquals(1, store.commits)
        assertThrows(CancellationException::class.java) { repository.save(entry, expected) }
        store.onWrite = {}
        repository.save(changed, displayed = old)
        assertTrue(repository.read().entries == listOf(changed))
        repository.reset(entry.dictionaryId)
        assertTrue(repository.read().entries.isEmpty())
    }

    @Test fun pendingClearCannotExposeOldRowsUnderTheNewGeneration() {
        val store = MemoryStore()
        val repository = DictionaryEditRepository(store)
        repository.save(entry)
        val expected = repository.generation()
        val clearer = FutureTask { repository.clear() }
        store.onRead = {
            store.onRead = {}
            Thread(clearer).start()
            awaitRevocation(repository, expected)
            // The reader owns the lock. Re-enter before the queued clear acquires it.
            assertThrows(CancellationException::class.java) { repository.read() }
            assertThrows(CancellationException::class.java) { repository.save(entry) }
            assertThrows(CancellationException::class.java) { repository.reset(entry.dictionaryId) }
        }
        assertThrows(CancellationException::class.java) { repository.read() }
        clearer.get(5, TimeUnit.SECONDS)
        assertTrue(store.deletedKey && repository.read().entries.isEmpty())
    }

    @Test fun clearDuringWriteCannotRevivePreviouslyQueuedEdits() {
        val store = MemoryStore()
        val repository = DictionaryEditRepository(store)
        val expected = repository.generation()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        store.onWrite = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        val writer = FutureTask { repository.save(entry, expected) }
        val clearer = FutureTask { repository.clear() }
        Thread(writer).start()
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            Thread(clearer).start()
            awaitRevocation(repository, expected)
        } finally { release.countDown() }
        clearer.get(5, TimeUnit.SECONDS)
        val failure = assertThrows(ExecutionException::class.java) { writer.get(5, TimeUnit.SECONDS) }
        assertTrue(failure.cause is CancellationException)
        assertEquals(0, store.commits)
        assertTrue(requireNotNull(store.lastWrite).all { it == 0.toByte() })
        assertThrows(CancellationException::class.java) { repository.save(entry, expected) }
        assertTrue(repository.read().entries.isEmpty())
    }

    private fun awaitRevocation(repository: DictionaryEditRepository, expected: Long) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
        while (repository.generation() == expected && System.nanoTime() < deadline) Thread.yield()
        assertNotEquals(expected, repository.generation())
    }

    private class MemoryStore : EncryptedStore {
        var commits = 0
        var bytes: ByteArray? = null
        var lastRead: ByteArray? = null
        var lastWrite: ByteArray? = null
        var failWrite = false
        var failDelete = false
        var deletedKey = false
        var onRead: () -> Unit = {}
        var onWrite: () -> Unit = {}
        override fun read(): ByteArray? { onRead(); return bytes?.copyOf().also { lastRead = it } }
        override fun write(plaintext: ByteArray) = writeGuarded(plaintext) {}
        override fun writeGuarded(plaintext: ByteArray, beforeCommit: () -> Unit) {
            lastWrite = plaintext; onWrite()
            if (failWrite) throw IOException()
            beforeCommit()
            bytes = plaintext.copyOf()
            commits++
        }
        override fun delete(deleteKey: Boolean) {
            if (failDelete) throw IOException()
            deletedKey = deleteKey; bytes = null
        }
    }
}
