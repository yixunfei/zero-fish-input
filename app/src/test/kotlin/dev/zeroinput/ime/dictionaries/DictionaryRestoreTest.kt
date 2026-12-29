package dev.zeroinput.ime.dictionaries

import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.DictionaryEdit
import dev.zeroinput.userdata.DictionaryEditRepository
import dev.zeroinput.userdata.DictionaryWord
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

class DictionaryRestoreTest {
    private val id = "builtin_jichu"
    private val store = StagedStore()
    private val edits = DictionaryEditRepository(store)
    private val changes = DictionaryEditChanges(edits.generation())

    private fun displayed() = edits.displayed(listOf(id)).getValue(id)

    @Test fun saveRenameAndUndoDuringBundledReplacementCannotBeErased() {
        val added = DictionaryEdit(id, null, DictionaryWord("词", "ci", 1))
        val operations = listOf<() -> Unit>({ edits.save(added) }, { edits.rename(id, "Fixture") }, { edits.undo(added) })
        for (operation in operations) {
            val target = changes.prepareReset(displayed())
            val before = edits.revision()
            var writes = 0
            store.beforeWrite = { writes++ }
            val conflict = assertThrows(DictionaryRestoreConflict::class.java) {
                restoreDictionaryOriginal(edits, id, target, { true }) {
                    operation()
                    assertSame(before, edits.revision())
                }
            }
            assertTrue(conflict.bundledRestored)
            assertSame(before, edits.revision())
            assertEquals(1, writes)
        }
        assertTrue(edits.read().entries.isEmpty())
        assertEquals("Fixture", edits.read().names[id])
    }

    @Test fun changeAfterListDisplayCannotBeAdoptedByConfirmingAnOldDialog() {
        val old = displayed()
        edits.rename(id, "Fresh")
        val target = changes.prepareReset(old)
        val conflict = assertThrows(DictionaryRestoreConflict::class.java) {
            restoreDictionaryOriginal(edits, id, target, { true }) { fail("An old dialog replaced a public table") }
        }
        assertFalse(conflict.bundledRestored)
        assertThrows(DictionaryRestoreConflict::class.java) {
            restoreDictionaryOriginal(edits, id, target, { true }, null)
        }
        assertEquals("Fresh", edits.read().names[id])
    }

    @Test fun aLostReceiptAfterPublishingAnEditAlsoInvalidatesTheDisplayedVersion() {
        val target = changes.prepareReset(displayed())
        store.afterWrite = { throw IOException() }
        assertThrows(IOException::class.java) { edits.rename(id, "Fresh") }
        store.afterWrite = {}
        assertThrows(DictionaryRestoreConflict::class.java) {
            restoreDictionaryOriginal(edits, id, target, { true }, null)
        }
        assertEquals("Fresh", edits.read().names[id])
    }

    @Test fun unrelatedChangesAndRejectedWritesDoNotInvalidateConfirmedRestores() {
        edits.rename(id, "First")
        val target = changes.prepareReset(displayed())
        restoreDictionaryOriginal(edits, id, target, { true }) {
            edits.rename("other", "Other")
            store.beforeWrite = { throw IOException() }
            assertThrows(IOException::class.java) { edits.rename(id, "Second", displayedName = "First") }
            store.beforeWrite = {}
        }
        assertEquals(mapOf("other" to "Other"), edits.read().names)
    }

    @Test fun delayedBundledPublicationCannotCancelItsOwnStagedEditWrite() {
        edits.rename(id, "Fixture")
        edits.save(DictionaryEdit(id, null, DictionaryWord("词", "ci", 1)))
        val active = AtomicBoolean(true)
        val target = changes.prepareReset(displayed())
        val firstNotice = AtomicReference<DictionaryEditRepository.Revision>()
        val staged = CountDownLatch(1)
        val release = CountDownLatch(1)
        store.beforeWrite = { staged.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        val reset = FutureTask {
            restoreDictionaryOriginal(edits, id, target, { active.get() }) { firstNotice.set(edits.revision()) }
        }
        Thread(reset).start()
        try {
            assertTrue(staged.await(5, TimeUnit.SECONDS))
            assertSame(target, edits.revision())
            if (changes.shouldReload(firstNotice.get())) active.set(false)
            assertTrue(active.get())
        } finally { release.countDown() }
        reset.get(5, TimeUnit.SECONDS)
        assertFalse(changes.shouldReload(edits.revision()))
        assertTrue(edits.read().names.isEmpty() && edits.read().entries.isEmpty())
        edits.clear()
        assertTrue(changes.shouldReload(edits.revision()))
        assertFalse(changes.shouldReload(firstNotice.get()))
    }

    @Test fun failedSecondStepReportsPartialRestoreWithoutReplayingEitherWrite() {
        edits.rename(id, "Fixture")
        var restored = 0
        var writes = 0
        store.beforeWrite = { writes++; throw IOException() }
        val target = changes.prepareReset(displayed())
        assertThrows(IncompleteDictionaryRestore::class.java) {
            restoreDictionaryOriginal(edits, id, target, { true }) { restored++ }
        }
        assertEquals(1, restored)
        assertEquals(1, writes)
        assertFalse(changes.shouldReload(edits.revision()))
        assertTrue(edits.read().names.containsKey(id))
    }

    @Test fun concurrentClearWithTheSameTargetNumberIsExternalAndRevokesTheOldRestore() {
        val target = changes.prepareReset(displayed())
        edits.clear()
        assertTrue(changes.shouldReload(edits.revision()))
        edits.rename(id, "Fresh")
        assertThrows(CancellationException::class.java) { edits.reset(id, target) }
        assertThrows(CancellationException::class.java) {
            restoreDictionaryOriginal(edits, id, target, { true }) { fail("Stale restore reached public storage") }
        }
        assertTrue(edits.read().names.containsKey(id))
    }

    private class StagedStore : EncryptedStore {
        private var bytes: ByteArray? = null
        var beforeWrite: () -> Unit = {}
        var afterWrite: () -> Unit = {}
        override fun read() = bytes?.copyOf()
        override fun write(plaintext: ByteArray) { bytes = plaintext.copyOf(); afterWrite() }
        override fun writeGuarded(plaintext: ByteArray, beforeCommit: () -> Unit) {
            beforeWrite()
            super.writeGuarded(plaintext, beforeCommit)
        }
        override fun delete(deleteKey: Boolean) { bytes = null }
    }
}
