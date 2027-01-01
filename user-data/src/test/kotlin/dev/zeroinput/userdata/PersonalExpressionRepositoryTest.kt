package dev.zeroinput.userdata

import dev.zeroinput.security.EncryptedStore
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class PersonalExpressionRepositoryTest {
    @Test fun displayedFavoriteChecksOnlyItsEntryAndExpectedSelectionUnderTheWriteLock() {
        val repo = PersonalExpressionRepository(MemoryStore(), TestExportCipher())
        val first = repo.save(null, "(^_^)", "Happy", "", "happy")
        val second = repo.save(null, "(^o^)", "Joy", "", "happy")
        val generation = repo.generation()
        fun select(item: PersonalExpression) = repo.favorite(item.value, true, generation, displayed = item)
        select(first)
        select(second)
        assertEquals(listOf(first.value, second.value), repo.read().favorites.toList())
        val before = repo.snapshot()
        failure(ExpressionFailure.ENTRY_CHANGED) { select(first) }
        failure(ExpressionFailure.ENTRY_CHANGED) { repo.favorite(second.value, false, displayed = first) }
        assertEquals(before, repo.snapshot())
        repo.favorite(first.value, false, displayed = first)
        val edited = repo.save(first, first.value, "Updated", "", first.group)
        failure(ExpressionFailure.ENTRY_CHANGED) { select(first) }
        repo.remove(edited)
        repo.save(null, edited.value, edited.name, edited.keywords, edited.group)
        failure(ExpressionFailure.ENTRY_CHANGED) { select(edited) }
        assertEquals(setOf(second.value), repo.read().favorites)
        repo.clear()
        failure(ExpressionFailure.CANCELLED) { select(second) }
    }

    @Test fun editingPreservesFavoriteAndCustomOrder() {
        val repo = dev.zeroinput.userdata.PersonalExpressionRepository(MemoryStore())
        val first = repo.save(null,"a","one","","happy")
        repo.save(null,"b","two","","happy")
        repo.favorite("a",true)
        repo.favorite("b",true)
        assertTrue(repo.read().favorites.toList() == listOf("a","b"))
        val renamed = repo.save(first,"a","renamed","","happy")
        assertTrue(repo.read().favorites.toList() == listOf("a","b"))
        repo.save(renamed, "c", "renamed", "", "happy")
        assertTrue(repo.read().favorites.toList() == listOf("c", "b"))
        assertTrue(repo.read().custom.first().id == first.id)
    }
    @Test fun importReleasesPlaintextBeforeReadingTheLocalLibrary() {
        val delegate = TestExportCipher()
        lateinit var plaintext: ByteArray
        val cipher = object : EncryptedExportCipher by delegate {
            override fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray =
                delegate.decrypt(payload, associatedData).also { plaintext = it }
        }
        val source = PersonalExpressionRepository(MemoryStore(), delegate)
        source.favorite("fixture", true)
        val store = MemoryStore()
        var checked = false
        store.onRead = {
            assertTrue(plaintext.all { it == 0.toByte() })
            checked = true
        }
        val target = PersonalExpressionRepository(store, cipher)
        target.importEncrypted(source.exportEncrypted())
        assertTrue(checked)
        assertEquals(setOf("fixture"), target.read().favorites)
    }

    @Test fun revocationDuringEncryptionWipesTheUnclaimedBackup() {
        var current = true
        val encrypted = byteArrayOf(42)
        val cipher = object : EncryptedExportCipher by TestExportCipher() {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                current = false
                return encrypted
            }
        }
        val repository = PersonalExpressionRepository(MemoryStore(), cipher)
        failure(ExpressionFailure.CANCELLED) { repository.exportEncrypted { current } }
        assertTrue(encrypted.all { it == 0.toByte() })
    }

    @Test fun failedDecryptionOnlyReportsCorruptionForACurrentRequest() {
        var current = true
        val cipher = object : EncryptedExportCipher by TestExportCipher() {
            override fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray {
                current = false
                throw IOException()
            }
        }
        val repository = PersonalExpressionRepository(MemoryStore(), cipher)
        failure(ExpressionFailure.CANCELLED) { repository.importEncrypted(byteArrayOf(1)) { current } }
        failure(ExpressionFailure.CORRUPT) { repository.importEncrypted(byteArrayOf(1)) }
    }

    @Test fun revocationDuringDecryptionDiscardsPlaintextBeforeDecoding() {
        var current = true
        val plaintext = byteArrayOf(42)
        val cipher = object : EncryptedExportCipher by TestExportCipher() {
            override fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray {
                current = false
                return plaintext
            }
        }
        val repository = PersonalExpressionRepository(MemoryStore(), cipher)
        repository.favorite("fixture", true)
        val revision = repository.revision()
        failure(ExpressionFailure.CANCELLED) { repository.importEncrypted(byteArrayOf(1)) { current } }
        assertTrue(plaintext.all { it == 0.toByte() })
        assertEquals(revision, repository.revision())
        assertTrue(repository.read().favorites == setOf("fixture"))
    }

    @Test fun customTextAndFavoritesSurviveReloadWithoutChangingSpacesOrUnicode() {
        val store = MemoryStore()
        val repo = PersonalExpressionRepository(store, TestExportCipher())
        val value = "( ^_^ ) " + "\uD83D\uDC4D\uD83C\uDFFD"
        val entry = repo.save(null, value, "Greeting", "hello nihao", "greetings")
        repo.favorite(value, true)
        val loaded = PersonalExpressionRepository(store, TestExportCipher()).read()
        assertEquals(entry, loaded.custom.single())
        assertEquals(setOf(value), loaded.favorites)
        assertTrue(checkNotNull(store.lastWrite).all { it == 0.toByte() })
        assertTrue(checkNotNull(store.lastRead).all { it == 0.toByte() })
    }

    @Test fun editsMoveFavoritesAndDeletionRemovesTheFavorite() {
        val repo = PersonalExpressionRepository(MemoryStore())
        val old = repo.save(null, "(^_^)", "Happy", "happy", "happy")
        repo.favorite(old.value, true)
        val edited = repo.save(old, "(^o^)", "Joy", "joy", "happy")
        assertEquals(setOf("(^o^)"), repo.read().favorites)
        repo.remove(edited)
        assertEquals(PersonalExpressions(), repo.read())
    }

    @Test fun duplicateValuesAndDeletedEntriesAreRejectedWithoutMutation() {
        val repo = PersonalExpressionRepository(MemoryStore())
        val entry = repo.save(null, "(^_^)", "Happy", "", "happy")
        failure(ExpressionFailure.DUPLICATE) { repo.save(null, entry.value, "Other", "", "happy") }
        assertEquals(listOf(entry), repo.read().custom)
        repo.remove(entry)
        val replacement = repo.save(null, entry.value, entry.name, entry.keywords, entry.group)
        val before = repo.snapshot()
        failure(ExpressionFailure.ENTRY_CHANGED) { repo.save(entry, "other", "Other", "", "happy") }
        failure(ExpressionFailure.ENTRY_CHANGED) { repo.remove(entry) }
        assertTrue(repo.snapshot() == before && before.data.custom.single() == replacement)
    }

    @Test fun metadataChangesRejectStaleEditsAndDeletesBeforeWritingOrMovingFavorites() {
        val store = MemoryStore()
        val repo = PersonalExpressionRepository(store)
        val displayed = repo.save(null, "(^_^)", "Happy", "", "happy")
        repo.favorite(displayed.value, true)
        repo.save(displayed, displayed.value, displayed.name, "new keyword", displayed.group)
        val before = repo.snapshot()
        store.onWrite = { fail("Unexpected stale write") }
        failure(ExpressionFailure.ENTRY_CHANGED) { repo.save(displayed, "(^o^)", "Joy", "", "happy") }
        failure(ExpressionFailure.ENTRY_CHANGED) { repo.remove(displayed) }
        assertTrue(repo.snapshot() == before)
    }

    @Test fun unrelatedEditsAndUnfavoritingDoNotBlockEditingTheDisplayedEntry() {
        val repo = PersonalExpressionRepository(MemoryStore())
        val entry = repo.save(null, "(^_^)", "Happy", "", "happy")
        repo.favorite(entry.value, true)
        val displayed = repo.read().custom.single()
        val other = repo.save(null, "(^o^)", "Joy", "", "happy")
        repo.favorite(other.value, true)
        repo.favorite(entry.value, false)
        val edited = repo.save(displayed, "(^.^)", "Smile", "", "happy")
        assertTrue(repo.read() == PersonalExpressions(listOf(edited, other), setOf(other.value)))
    }

    @Test fun invalidUnicodeControlsAndOversizedFieldsCannotBeStored() {
        val repo = PersonalExpressionRepository(MemoryStore())
        for (value in listOf("", "  ", "a\u0000b", "a\nb", "\uD800", "\uDC00", "\u202eabc", "x".repeat(129))) {
            failure(ExpressionFailure.INVALID) { repo.save(null, value, "Fixture", "", "happy") }
        }
        failure(ExpressionFailure.INVALID) { repo.save(null, "a", "n".repeat(49), "", "happy") }
        failure(ExpressionFailure.INVALID) { repo.save(null, "a", "name", "k".repeat(257), "happy") }
        failure(ExpressionFailure.INVALID) { repo.save(null, "a", "name", "", "../happy") }
        assertEquals(PersonalExpressions(), repo.read())
    }

    @Test fun failedWritesKeepThePreviouslyPersistedStateAndClearTemporaryBytes() {
        val store = MemoryStore()
        val repo = PersonalExpressionRepository(store, TestExportCipher())
        val old = repo.save(null, "(^_^)", "Happy", "", "happy")
        store.failWrite = true
        failure(ExpressionFailure.STORAGE) { repo.favorite(old.value, true) }
        failure(ExpressionFailure.STORAGE) { repo.remove(old) }
        assertEquals(PersonalExpressions(listOf(old)), repo.read())
        assertTrue(checkNotNull(store.lastWrite).all { it == 0.toByte() })
    }

    @Test fun clearDeletesTheDedicatedKeyAndRejectsPreviouslyQueuedOperations() {
        val store = MemoryStore()
        val repo = PersonalExpressionRepository(store, TestExportCipher())
        val generation = repo.generation()
        repo.favorite("(^_^)", true)
        repo.clear()
        failure(ExpressionFailure.CANCELLED) { repo.favorite("(^_^)", true, generation) }
        assertTrue(store.deletedKey)
        assertNull(store.bytes)
        assertEquals(PersonalExpressions(), repo.read())
    }

    @Test fun clearWaitingForTheLockCannotLabelOldExpressionsWithTheNewRevision() {
        val repo = PersonalExpressionRepository(MemoryStore(), TestExportCipher())
        repo.save(null, "fixture", "sample", "", "custom")
        val old = repo.generation()
        val before = repo.snapshot()
        val clear = java.util.concurrent.FutureTask { repo.clear() }
        var pendingRevision = -1L
        try {
            failure(ExpressionFailure.CANCELLED) {
                repo.snapshot(old) {
                    thread { clear.run() }
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                    while (repo.generation() == old && System.nanoTime() < deadline) Thread.yield()
                    assertNotEquals(old, repo.generation())
                    pendingRevision = repo.revision()
                    failure(ExpressionFailure.STORAGE) { repo.snapshot() }
                    true
                }
            }
        } finally {
            clear.get(5, TimeUnit.SECONDS)
        }
        val after = repo.snapshot()
        assertNotEquals(before.revision, after.revision)
        assertNotEquals(pendingRevision, after.revision)
        assertTrue(after.data.custom.isEmpty())
    }

    @Test fun failedDeletionBlocksReadsAndUpdatesUntilClearSucceeds() {
        val store = MemoryStore()
        val repo = PersonalExpressionRepository(store, TestExportCipher())
        repo.favorite("(^_^)", true)
        store.failDelete = true
        failure(ExpressionFailure.STORAGE) { repo.clear() }
        failure(ExpressionFailure.STORAGE) { repo.read() }
        failure(ExpressionFailure.STORAGE) { repo.favorite("other", true) }
        store.failDelete = false
        repo.clear()
        assertEquals(PersonalExpressions(), repo.read())
    }

    @Test fun cancellationDuringReadIsRecheckedBeforeEncryptedWrite() {
        val store = MemoryStore()
        val repo = PersonalExpressionRepository(store, TestExportCipher())
        var current = true
        store.onRead = { current = false }
        failure(ExpressionFailure.CANCELLED) { repo.favorite("(^_^)", true, isCurrent = { current }) }
        assertNull(store.bytes)
    }

    @Test fun clearDuringAnActiveWriteErasesTheResultAndRejectsOldWaitingWrites() {
        val store = MemoryStore()
        val repo = PersonalExpressionRepository(store, TestExportCipher())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val old = repo.generation()
        store.onWrite = { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        val writer = thread { repo.favorite("(^_^)", true, old) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val clearer = thread { repo.clear() }
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (repo.generation() == old && System.nanoTime() < deadline) Thread.yield()
            assertNotEquals(old, repo.generation())
        } finally { release.countDown(); writer.join(5000); clearer.join(5000) }
        assertFalse(writer.isAlive)
        assertFalse(clearer.isAlive)
        failure(ExpressionFailure.CANCELLED) { repo.favorite("old", true, old) }
        assertNull(store.bytes)
    }

    @Test fun corruptVersionsTruncationAndTrailingDataAreNeverOverwritten() {
        val store = MemoryStore()
        PersonalExpressionRepository(store, TestExportCipher()).favorite("(^_^)", true)
        val original = checkNotNull(store.bytes)
        val malformed = listOf(original.copyOf(5), original + byteArrayOf(0),
            original.copyOf().apply { this[7] = 2 }, original.copyOf().apply { this[11] = 127 })
        for (bytes in malformed) {
            store.bytes = bytes
            val repo = PersonalExpressionRepository(store, TestExportCipher())
            failure(ExpressionFailure.CORRUPT) { repo.read() }
            failure(ExpressionFailure.CORRUPT) { repo.favorite("extra", true) }
            assertArrayEquals(bytes, store.bytes)
        }
    }

    @Test fun capacityRejectsTheWholeUpdateAndAllowsExistingFavorites() {
        val store = MemoryStore()
        store.bytes = PersonalExpressionFormat.encode(PersonalExpressions(
            favorites = (0 until ExpressionLimits.FAVORITES).map { "fixture-$it" }.toSet()))
        val repo = PersonalExpressionRepository(store, TestExportCipher())
        repo.favorite("fixture-0", true)
        failure(ExpressionFailure.CAPACITY) { repo.favorite("extra", true) }
        assertEquals(ExpressionLimits.FAVORITES, repo.read().favorites.size)
    }

    @Test fun encryptedExportRoundTripsAndRejectsTampering() {
        val cipher = TestExportCipher()
        val source = PersonalExpressionRepository(MemoryStore(), cipher)
        val entry = source.save(null, "(^_^)", "Happy", "happy", "happy")
        source.favorite(entry.value, true)
        val payload = source.exportEncrypted()
        val target = PersonalExpressionRepository(MemoryStore(), cipher)
        assertEquals(1, target.importEncrypted(payload))
        assertEquals(source.read().custom.map { it.copy(id = "") }, target.read().custom.map { it.copy(id = "") })
        assertEquals(source.read().favorites, target.read().favorites)
        payload[0] = 0
        assertThrows(ExpressionException::class.java) { target.importEncrypted(payload) }
    }

    @Test fun revokedImportCannotDecryptEvenIfThePickerHadAlreadyFinishedReading() {
        var decryptions = 0
        val cipher = object : EncryptedExportCipher by TestExportCipher() {
            override fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray {
                decryptions++
                error("Revoked import")
            }
        }
        val repo = PersonalExpressionRepository(MemoryStore(), cipher)
        val old = repo.generation()
        repo.clear()
        failure(ExpressionFailure.CANCELLED) { repo.importEncrypted(byteArrayOf(1), old) }
        failure(ExpressionFailure.CANCELLED) { repo.importEncrypted(byteArrayOf(1), isCurrent = { false }) }
        assertEquals(0, decryptions)
    }

    @Test fun revokedExportNeverCreatesKeyAfterClear() {
        val store = MemoryStore()
        var encryptions = 0
        val cipher = object : EncryptedExportCipher by TestExportCipher() {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                encryptions++
                return byteArrayOf(1)
            }
        }
        val repo = PersonalExpressionRepository(store, cipher)
        val old = repo.generation()
        repo.clear()
        failure(ExpressionFailure.CANCELLED) { repo.exportEncrypted(old) }
        var current = true
        store.onRead = { current = false }
        failure(ExpressionFailure.CANCELLED) { repo.exportEncrypted(isCurrent = { current }) }
        assertEquals(0, encryptions)
    }

    private fun failure(expected: ExpressionFailure, block: () -> Unit) {
        assertEquals(expected, assertThrows(ExpressionException::class.java, block).failure)
    }

    private class MemoryStore : EncryptedStore {
        var bytes: ByteArray? = null
        var lastRead: ByteArray? = null
        var lastWrite: ByteArray? = null
        var failWrite = false
        var failDelete = false
        var deletedKey = false
        var onRead: () -> Unit = {}
        var onWrite: () -> Unit = {}
        override fun read(): ByteArray? { onRead(); return bytes?.copyOf()?.also { lastRead = it } }
        override fun write(plaintext: ByteArray) {
            lastWrite = plaintext
            onWrite()
            if (failWrite) throw IOException("Fixture failure")
            bytes = plaintext.copyOf()
        }
        override fun delete(deleteKey: Boolean) {
            if (failDelete) throw IOException("Fixture failure")
            deletedKey = deleteKey
            bytes = null
        }
    }

    private class TestExportCipher : EncryptedExportCipher {
        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
            byteArrayOf(0x24) + plaintext

        override fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray {
            if (payload.firstOrNull() != 0x24.toByte()) error("tampered")
            return payload.copyOfRange(1, payload.size)
        }
    }
}
