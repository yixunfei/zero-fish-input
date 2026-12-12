package dev.zeroinput.ime.localmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class LocalModelStoreTest {
    @get:Rule val temp = TemporaryFolder()

    private val weights = "synthetic weights".toByteArray()
    private val altered = "synthetic weight!".toByteArray()

    @Test fun `corrupt or incompatible upgrade preserves the earlier verified release`() {
        val first = gguf(weights)
        val second = gguf(altered)
        val root = temp.newFolder()
        val store = LocalModelStore(root, listOf(first, second))
        install(store, first, weights)
        assertThrows(DamagedLocalModel::class.java) { install(store, second, weights) }
        assertThrows(DamagedLocalModel::class.java) { install(store, second, altered + 0) }
        assertThrows(DamagedLocalModel::class.java) { install(store, second, altered.copyOf(3)) }
        assertThrows(IllegalArgumentException::class.java) {
            install(store, second, altered, validate = { throw IllegalArgumentException() })
        }
        assertEquals(first, store.installed(first.id))
        assertEquals(1, root.resolve(first.id).listFiles().orEmpty().count { it.isDirectory })
        val reopened = LocalModelStore(root, listOf(first, second))
        reopened.acquire(first.id) { false }.use { assertEquals(first, it?.release) }
    }

    @Test fun `upgrade and removal defer reclamation until each existing lease closes`() {
        val first = gguf(weights)
        val second = gguf(altered)
        val store = LocalModelStore(temp.newFolder(), listOf(first, second))
        install(store, first, weights)
        val firstLease = checkNotNull(store.acquire(first.id) { false })
        install(store, second, altered)
        val secondLease = checkNotNull(store.acquire(first.id) { false })
        val firstFile = firstLease.files.single()
        val secondFile = secondLease.files.single()
        assertTrue(firstFile.isFile)
        assertNotEquals(firstFile, secondFile)
        firstLease.close()
        firstLease.close()
        assertFalse(firstFile.exists())
        store.remove(first.id)
        assertNull(store.acquire(first.id) { false })
        assertTrue(secondFile.isFile)
        secondLease.close()
        assertFalse(secondFile.exists())
    }

    @Test fun `cancelled and removed installations cannot publish late`() {
        val release = gguf(weights)
        val store = LocalModelStore(temp.newFolder(), listOf(release))
        var stopped = false
        assertThrows(CancellationException::class.java) {
            store.install(release, { weights.inputStream() }, {}, { stopped }) { stopped = true }
        }
        assertThrows(CancellationException::class.java) {
            install(store, release, weights, validate = { store.remove(release.id) })
        }
        assertNull(store.installed(release.id))
        install(store, release, weights)
        assertNotNull(store.installed(release.id))
    }

    @Test fun `unreviewed releases and low space are rejected before opening the source`() {
        val release = gguf(weights)
        val store = LocalModelStore(temp.newFolder(), listOf(release), availableBytes = { 1 })
        val source: (LocalModelFile) -> Nothing = { error("Source must remain closed") }
        assertThrows(IllegalArgumentException::class.java) {
            store.install(gguf(altered), source, {}, { false }, {})
        }
        assertThrows(ModelSpaceUnavailable::class.java) {
            store.install(release, source, {}, { false }, {})
        }
        assertNull(store.installed(release.id))
    }

    @Test fun `startup discards unpublished work and acquisition rejects modified weights`() {
        val release = gguf(weights)
        val root = temp.newFolder()
        val initial = LocalModelStore(root, listOf(release))
        install(initial, release, weights)
        initial.acquire(release.id) { false }.use { checkNotNull(it).files.single().writeBytes(altered) }
        val abandoned = root.resolve(release.id).resolve("staging-aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        assertTrue(abandoned.mkdir())
        abandoned.resolve("partial").writeBytes(weights)
        val reopened = LocalModelStore(root, listOf(release))
        assertNull(reopened.acquire(release.id) { false })
        assertTrue(reopened.status(release.id).failedCheck)
        assertThrows(DamagedLocalModel::class.java) { install(reopened, release, altered) }
        assertTrue(reopened.status(release.id).failedCheck)
        install(reopened, release, weights)
        assertFalse(reopened.status(release.id).failedCheck)
        assertFalse(abandoned.exists())
    }

    @Test fun cancelledVerificationAndOldReadersCannotFlagAReplacement() {
        val release = gguf(weights)
        val store = LocalModelStore(temp.newFolder(), listOf(release))
        install(store, release, weights)
        assertThrows(CancellationException::class.java) { store.acquire(release.id) { true } }
        assertFalse(store.status(release.id).failedCheck)
        val file = checkNotNull(store.acquire(release.id) { false }).use { it.files.single() }
        file.writeBytes(altered)
        var replaced = false
        assertNull(store.acquire(release.id) {
            if (!replaced) {
                install(store, release, weights)
                replaced = true
            }
            false
        })
        assertTrue(replaced)
        assertFalse(store.status(release.id).failedCheck)
        val current = checkNotNull(store.acquire(release.id) { false }).use { it.files.single() }
        assertTrue(current.delete())
        assertNull(store.acquire(release.id) { false })
        assertTrue(store.status(release.id).failedCheck)
        store.remove(release.id)
        assertEquals(LocalModelStore.Status(null, false), store.status(release.id))
    }

    @Test fun `GGUF shard files must retain reviewed order and stay below two GiB`() {
        val shards = (1..2).map { spec("Model-Q4_K_M-0000$it-of-00002.gguf", weights) }
        val ordered = LocalModelRelease("text", LocalModelFormat.GGUF_Q4_K_M, 2L * weights.size, "a".repeat(64), shards)
        assertEquals(shards, ordered.files)
        assertThrows(IllegalArgumentException::class.java) {
            LocalModelRelease("text", ordered.format, ordered.downloadBytes, "a".repeat(64), shards.reversed())
        }
        assertThrows(IllegalArgumentException::class.java) {
            shards.first().copy(bytes = 2L shl 30)
        }
        assertThrows(IllegalArgumentException::class.java) { shards.first().copy(name = "../weights.gguf") }
    }

    private fun install(
        store: LocalModelStore,
        release: LocalModelRelease,
        contents: ByteArray,
        validate: (List<File>) -> Unit = {},
    ) = store.install(release, { contents.inputStream() }, validate, { false }, {})

    private fun gguf(contents: ByteArray) = LocalModelRelease(
        "text", LocalModelFormat.GGUF_Q4_K_M, contents.size.toLong(), "a".repeat(64),
        listOf(spec("Model-Q4_K_M.gguf", contents)),
    )

    private fun spec(name: String, contents: ByteArray) = LocalModelFile(
        name, contents.size.toLong(), MessageDigest.getInstance("SHA-256").digest(contents).modelHex(),
    )
}
