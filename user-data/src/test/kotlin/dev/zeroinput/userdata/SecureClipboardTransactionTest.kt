package dev.zeroinput.userdata

import dev.zeroinput.security.AuthenticationGrant
import dev.zeroinput.security.EncryptedStore
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class SecureClipboardTransactionTest {
    @Test fun purgeRevokesTheIndexBeforeNotificationUntilEveryOverlappingClearFinishes() {
        val vault = SecureClipboardVault(Store(), Store())
        val entry = vault.add("", "fixture", grant())
        val old = vault.captureGeneration()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val notifications = AtomicInteger()
        val registration = vault.observeDeletion {
            if (notifications.incrementAndGet() == 1) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        val purge = FutureTask { vault.purge() }
        thread { purge.run() }
        val pending: Long
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            pending = vault.captureGeneration()
            assertNotEquals(old, pending)
            assertThrows(IOException::class.java) { vault.summaries() }
            assertThrows(IOException::class.java) { vault.count() }
            assertThrows(IOException::class.java) { vault.read(entry.id, grant(), pending) }
            vault.purge()
            assertThrows(IOException::class.java) { vault.summaries() }
        } finally {
            release.countDown()
            purge.get(5, TimeUnit.SECONDS)
            registration.close()
        }
        assertEquals(4, notifications.get())
        assertThrows(CancellationException::class.java) { vault.add("", "fixture", grant(), pending) }
        assertTrue(vault.summaries().isEmpty())
    }

    @Test fun assemblyChecksSourceMembershipAndDeletionUnderTheVaultLock() {
        val vault = SecureClipboardVault(Store(), Store())
        val first = vault.add("", "first", grant())
        val second = vault.add("", "second", grant())
        val selected = listOf(first.id, second.id)
        val generation = vault.captureGeneration()
        val once = grant()
        assertEquals("first", vault.readForAssembly(first.id, selected, once, generation) { true })
        assertThrows(IllegalArgumentException::class.java) { vault.readForAssembly(second.id, selected, once, generation) { true } }
        assertThrows(IllegalArgumentException::class.java) {
            vault.addAssembly(listOf("missing"), charArrayOf('a'), grant(), generation) { true }
        }
        vault.remove(second.id, grant())
        assertThrows(CancellationException::class.java) { vault.addAssembly(selected, charArrayOf('a'), grant(), generation) { true } }
        assertEquals(1, vault.count())
    }

    @Test fun indexFailureRollsBackWithoutSavingTheAddition() {
        val body = Store()
        val index = Store()
        val vault = SecureClipboardVault(body, index)
        val original = vault.add("fixture", "original", grant())
        index.failures = 1

        assertThrows(IOException::class.java) { vault.add("fixture", "new", grant()) }

        assertEquals(original.id, vault.summaries().single().id)
        assertEquals(original.id, SecureClipboardVault(body, index).metadata(grant()).single().id)
    }

    @Test fun bodyFailureAfterWritingRestoresBothFiles() {
        val body = Store()
        val index = Store()
        val vault = SecureClipboardVault(body, index)
        val original = vault.add("fixture", "original", grant())
        body.failures = 1

        assertThrows(IOException::class.java) { vault.remove(original.id, grant()) }

        val restarted = SecureClipboardVault(body, index)
        assertEquals(original.id, restarted.summaries().single().id)
        assertEquals("original", restarted.read(original.id, grant()))
    }

    @Test fun cancellationBeforeBodyCommitRestoresTheOldIndex() {
        val body = Store()
        val index = Store()
        val vault = SecureClipboardVault(body, index)
        val original = vault.add("fixture", "original", grant())
        var active = true
        index.afterWrite = { active = false }

        assertThrows(CancellationException::class.java) {
            vault.add("fixture", "cancelled", grant(), isActive = { active })
        }

        assertEquals(original.id, vault.summaries().single().id)
        assertEquals(original.id, SecureClipboardVault(body, index).metadata(grant()).single().id)
    }

    @Test fun cancellationAfterBodyCommitReturnsTheSavedItem() {
        val body = Store()
        val index = Store()
        val vault = SecureClipboardVault(body, index)
        var active = true
        body.afterWrite = { active = false }

        val saved = vault.add("fixture", "committed", grant(), isActive = { active })

        assertFalse(active)
        assertEquals(saved.id, vault.summaries().single().id)
        assertEquals("committed", SecureClipboardVault(body, index).read(saved.id, grant()))
    }

    @Test fun clearDuringFailedCommitCannotRestoreOldFiles() {
        val body = Store()
        val index = Store()
        val vault = SecureClipboardVault(body, index)
        vault.add("fixture", "original", grant())
        body.failures = 1
        body.afterWrite = { body.afterWrite = {}; vault.purge() }

        assertThrows(IOException::class.java) { vault.add("fixture", "new", grant()) }

        assertNull(body.bytes)
        assertNull(index.bytes)
        assertTrue(vault.summaries().isEmpty())
    }

    @Test fun failedBodyRollbackBlocksAccessUntilExplicitPurge() {
        val body = Store()
        val index = Store()
        val vault = SecureClipboardVault(body, index)
        vault.add("fixture", "original", grant())
        body.failures = 2

        assertThrows(IOException::class.java) { vault.add("fixture", "new", grant()) }
        assertThrows(IOException::class.java) { vault.summaries() }
        assertThrows(IOException::class.java) { vault.metadata(grant()) }
        assertThrows(IOException::class.java) { vault.read("fixture", grant()) }
        vault.purge()
        assertTrue(vault.summaries().isEmpty())
    }

    private fun grant() = AuthenticationGrant.afterSuccessfulSystemAuthentication()

    private class Store : EncryptedStore {
        var bytes: ByteArray? = null
        var failures = 0
        var afterWrite: () -> Unit = {}
        override fun read() = bytes?.copyOf()
        override fun write(plaintext: ByteArray) {
            bytes = plaintext.copyOf()
            afterWrite()
            if (failures > 0) {
                failures--
                throw IOException("Fixture write failure")
            }
        }
        override fun delete(deleteKey: Boolean) { bytes = null }
    }
}
