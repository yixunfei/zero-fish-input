package dev.zeroinput.userdata

import dev.zeroinput.security.AuthenticationGrant
import dev.zeroinput.security.EncryptedStore
import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class SecureClipboardIndexTest {
    @Test fun ordinalsIgnoreFileOrderAndPlaceAnAdditionWithAnEarlierClockAfterNewerRows() {
        val body = Store()
        val index = Store()
        val vault = SecureClipboardVault(body, index)
        val ids = List(3) { java.util.UUID(0L, it.toLong()).toString() }
        repeat(3) { vault.add("", "public fixture", grant()) }
        // Model rows loaded in different orders after repair, with a clock rollback on the final addition.
        fun setRows(store: Store, order: List<Int>) {
            val root = org.json.JSONObject(checkNotNull(store.bytes).decodeToString())
            val entries = root.getJSONArray("entries")
            order.forEachIndexed { position, index ->
                entries.getJSONObject(position).put("id", ids[index]).put("updatedAt", if (index == 0) 7 else 10)
            }
            store.bytes = root.toString().encodeToByteArray()
        }
        setRows(body, listOf(2, 1, 0))
        setRows(index, listOf(1, 0, 2))
        val restarted = SecureClipboardVault(body, index)
        val expected = listOf(ids[1], ids[2], ids[0])
        assertEquals(expected, restarted.summaries().map { it.id })
        assertEquals(expected, restarted.metadata(grant()).map { it.id })

        val draft = SecureClipboardMetadata(ids[1], "", null, 10)
        val existing = SecureClipboardMetadata(ids[2], "label", 1, 10)
        val added = SecureClipboardMetadata(ids[0], "", 1, 7)
        val rows = listOf(added, existing, draft).sortedWith(SecureClipboardMetadata.DISPLAY_ORDER)
        assertEquals(expected, rows.map { it.id })
    }

    @Test fun singleEntryReadWipesPlaintextAndRejectsAnInvalidLaterRecord() {
        val body = Store()
        val vault = SecureClipboardVault(body, Store())
        val requested = vault.add("", "first fixture", grant())
        vault.add("", "second fixture", grant())
        assertEquals("first fixture", vault.read(requested.id, grant()))
        assertTrue(checkNotNull(body.lastRead).all { it == 0.toByte() })

        val valid = checkNotNull(body.bytes).decodeToString()
        val invalid = valid.replace("\"second fixture\"", "false")
        assertNotEquals(valid, invalid)
        body.bytes = invalid.toByteArray()
        assertThrows(IOException::class.java) { vault.read(requested.id, grant()) }
        assertTrue(checkNotNull(body.lastRead).all { it == 0.toByte() })
    }

    @Test fun invalidLabelAndMalformedTextDoNotOverwriteTheExistingVault() {
        val body = Store()
        val vault = SecureClipboardVault(body, Store())
        val item = vault.add("fixture", "first fixture", grant())
        val writes = body.writes
        assertThrows(IllegalArgumentException::class.java) {
            vault.add("a".repeat(SecureClipboardVault.MAX_LABEL_LENGTH + 1), "fixture", grant())
        }
        assertThrows(IllegalArgumentException::class.java) { vault.add("fixture", "\uD800", grant()) }
        assertEquals(writes, body.writes)
        assertEquals("first fixture", vault.read(item.id, grant()))
    }

    @Test fun healthyMetadataReadsDoNotRewriteIndexEvenAfterRestart() {
        val body = Store()
        val index = Store()
        val vault = SecureClipboardVault(body, index)
        val item = vault.add("public label", "public text", grant())
        val writes = index.writes
        repeat(2) { assertEquals(item.id, vault.metadata(grant()).single().id) }
        assertEquals(item.id, SecureClipboardVault(body, index).metadata(grant()).single().id)
        assertEquals(writes, index.writes)
    }

    @Test fun transientIndexFailureIsReportedWithoutReadingBodyAndCanRetry() {
        val body = Store()
        val index = Store()
        SecureClipboardVault(body, index).add("public label", "public text", grant())
        val vault = SecureClipboardVault(body, index)
        val reads = body.reads
        index.failRead = true
        val failure = assertThrows(IOException::class.java) { vault.summaries() }
        assertFalse(failure.toString().contains("fixture marker"))
        assertNull(failure.cause)
        assertEquals(reads, body.reads)
        index.failRead = false
        assertEquals(1, vault.summaries().size)
        assertEquals(reads, body.reads)
    }

    @Test fun aRevokedIndexReloadDropsItsResultWithoutReadingTheBody() {
        val body = Store()
        val index = Store()
        val item = SecureClipboardVault(body, index).add("public label", "public text", grant())
        val vault = SecureClipboardVault(body, index)
        val reads = body.reads
        var current = true
        index.afterRead = { current = false }
        assertThrows(CancellationException::class.java) { vault.summaries { current } }
        assertEquals(reads, body.reads)
        assertEquals(item.id, vault.summaries().single().id)
        assertEquals("", vault.summaries().single().displayName)
    }

    @Test fun authenticatedMetadataRepairsMissingCorruptOrStaleIndexOnlyOnce() {
        for (damage in listOf<ByteArray?>(null, "broken".toByteArray(), "{\"format\":1,\"entries\":[]}".toByteArray())) {
            val body = Store()
            val index = Store()
            val item = SecureClipboardVault(body, index).add("public label", "public text", grant())
            index.bytes = damage
            val vault = SecureClipboardVault(body, index)
            val writes = index.writes
            assertEquals(item.id, vault.metadata(grant()).single().id)
            assertEquals(item.id, vault.summaries().single().id)
            vault.metadata(grant())
            assertEquals(writes + 1, index.writes)
            assertTrue(checkNotNull(body.lastRead).all { it == 0.toByte() })
        }
    }

    @Test fun failedIndexWriteHidesOldRowsUntilAuthenticatedRepair() {
        val body = Store()
        val index = Store()
        val vault = SecureClipboardVault(body, index)
        val item = vault.add("", "public text", grant())
        index.failWrite = true
        assertThrows(IOException::class.java) { vault.remove(item.id, grant()) }
        assertThrows(IOException::class.java) { vault.summaries() }
        assertThrows(IOException::class.java) { vault.metadata(grant()) }
        index.failWrite = false
        assertEquals(item.id, vault.metadata(grant()).single().id)
        assertEquals(item.id, vault.summaries().single().id)
    }

    @Test fun clearDuringIndexCheckCannotRecreateDeletedData() {
        val body = Store()
        val index = Store()
        SecureClipboardVault(body, index).add("", "public text", grant())
        val vault = SecureClipboardVault(body, index)
        index.afterRead = { vault.purge() }
        assertThrows(CancellationException::class.java) { vault.metadata(grant()) }
        assertNull(body.bytes)
        assertNull(index.bytes)
    }

    @Test fun consumedGrantCannotReadBodyOrRepairIndex() {
        val body = Store()
        val index = Store().apply { bytes = "broken".toByteArray() }
        val authorization = grant()
        assertTrue(authorization.consume())
        assertThrows(IllegalArgumentException::class.java) {
            SecureClipboardVault(body, index).metadata(authorization)
        }
        assertEquals(0, body.reads)
        assertEquals(0, index.writes)
    }

    @Test fun cancelledIndexReadCannotBeConvertedIntoARepairWrite() {
        val body = Store()
        val index = Store()
        SecureClipboardVault(body, index).add("", "public text", grant())
        val vault = SecureClipboardVault(body, index)
        val writes = index.writes
        index.afterRead = { throw CancellationException("fixture cancellation") }
        assertThrows(CancellationException::class.java) { vault.metadata(grant()) }
        assertEquals(writes, index.writes)
    }

    private fun grant() = AuthenticationGrant.afterSuccessfulSystemAuthentication()

    private class Store : EncryptedStore {
        var bytes: ByteArray? = null
        var lastRead: ByteArray? = null
        var reads = 0
        var writes = 0
        var failRead = false
        var failWrite = false
        var afterRead: () -> Unit = {}
        override fun read(): ByteArray? {
            reads++
            if (failRead) throw IOException("fixture marker")
            return bytes?.copyOf().also { lastRead = it; afterRead() }
        }
        override fun write(plaintext: ByteArray) {
            if (failWrite) throw IOException("fixture write failure")
            bytes = plaintext.copyOf()
            writes++
        }
        override fun delete(deleteKey: Boolean) { bytes = null }
    }
}
