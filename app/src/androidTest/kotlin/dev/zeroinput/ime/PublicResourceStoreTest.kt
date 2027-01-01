package dev.zeroinput.ime

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.languagepack.PublicResourcePack
import dev.zeroinput.languagepack.PublicResourceStore
import dev.zeroinput.languagepack.ResourceFileSpec
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PublicResourceStoreTest {
    @Test fun transientRegistryFailureIsDistinctFromADisabledResource() = withStore { store, directory ->
        val pack = pack(File(directory, "fixture.zip"), "rime/wanxiang-lts-zh-hans.gram", byteArrayOf(1, 2))
        store.install(pack, File(directory, "fixture.zip"))
        val revision = store.revision
        val blocked = File(directory, "public-resources/registry.json.bak")
        assertTrue(blocked.mkdir())
        assertTrue(store.list().none { it.enabled })
        assertThrows(java.io.IOException::class.java) { store.acquire(pack.id) }
        assertTrue(blocked.delete())
        requireNotNull(store.acquire(pack.id)).close()
        assertEquals(revision, store.revision)
        store.setEnabled(pack.id, false)
        assertNull(store.acquire(pack.id))
    }

    @Test fun unknownRegistryKeysCannotRestoreFirstUseDefaults() = withStore { store, directory ->
        val registry = File(directory, "public-resources/registry.json")
        store.setEnabled("mini-int8", false)
        val valid = registry.readText()
        for (bad in listOf(valid.replace("mini-int8", "mini-int9"),
            """{"mini-int8":{"enabled":false,"pak":{}}}""")) {
            assertNotEquals(valid, bad)
            registry.writeText(bad)
            assertTrue(store.list().none { it.enabled })
            assertNull(store.acquire("mini-int8"))
            assertEquals(bad, registry.readText())
            store.setEnabled("wanxiang-lts", true)
            assertEquals(listOf("wanxiang-lts"), store.list().filter { it.enabled }.map { it.pack.id })
        }
    }

    @Test fun damagedRegistryCannotAuthorizeCleanupOfAnUnrelatedDownload() = withStore { store, directory ->
        val archive = File(directory, "sample.zip")
        val data = byteArrayOf(1, 2, 3)
        val pack = pack(archive, "rime/wanxiang-lts-zh-hans.gram", data)
        store.install(pack, archive)
        val registry = File(directory, "public-resources/registry.json")
        val valid = registry.readText()
        val blob = File(registry.parentFile, pack.files.single().sha256)
        registry.writeText("{")
        val revision = store.revision
        assertThrows(IllegalStateException::class.java) { store.remove("handwriting") }
        assertThrows(IllegalStateException::class.java) { store.setEnabled(pack.id, false) }
        assertEquals(revision, store.revision)
        assertEquals("{", registry.readText())
        assertArrayEquals(data, blob.readBytes())
        registry.writeText(valid)
        requireNotNull(store.acquire(pack.id)).close()
    }

    @Test fun recoveryInstallDefersCollectionUntilAValidRegistryCanBeRead() = withStore { store, directory ->
        val archive = File(directory, "sample.zip")
        val name = "rime/wanxiang-lts-zh-hans.gram"
        val first = pack(archive, name, byteArrayOf(1))
        store.install(first, archive)
        val old = File(directory, "public-resources/${first.files.single().sha256}")
        File(directory, "public-resources/registry.json").writeText("{")
        val next = pack(archive, name, byteArrayOf(2))
        store.install(next, archive)
        assertTrue(old.isFile)
        assertEquals(listOf(next), store.list().filter { it.enabled }.map { it.pack })
        requireNotNull(store.acquire(next.id)).use { lease ->
            val active = File(lease.files.getValue(name).path)
            store.remove("handwriting")
            assertFalse(old.exists())
            assertArrayEquals(byteArrayOf(2), active.readBytes())
        }
    }

    @Test fun installingDuringPublicationCannotLoseTheNewlyRegisteredFile() = checkNestedInstall(remove = false)

    @Test fun reinstallingDuringRemovalCannotLoseTheNewlyRegisteredFile() = checkNestedInstall(remove = true)

    private fun checkNestedInstall(remove: Boolean) = withStore { store, directory ->
        val name = "rime/wanxiang-lts-zh-hans.gram"
        val firstArchive = File(directory, "first.zip")
        val first = pack(firstArchive, name, byteArrayOf(1))
        val nextArchive = File(directory, "next.zip")
        val data = byteArrayOf(2, 3)
        val next = pack(nextArchive, name, data)
        if (remove) store.install(first, firstArchive)
        val revision = store.revision
        var notifications = 0
        store.onPublished = {
            if (++notifications == 1) store.install(next, nextArchive)
        }
        if (remove) store.remove(first.id) else store.install(first, firstArchive)
        assertEquals(2, notifications)
        assertEquals(revision + 2, store.revision)
        assertEquals(next, store.list().single { it.pack.id == next.id }.pack)
        requireNotNull(store.acquire(next.id)).use {
            assertArrayEquals(data, File(it.files.getValue(name).path).readBytes())
        }
        assertFalse(File(directory, "public-resources/${first.files.single().sha256}").exists())
    }

    @Test fun damagedRegistryDisablesResourcesUntilExplicitReinstall() {
        withStore { store, directory ->
            val archive = File(directory, "test.zip")
            val pack = pack(archive, "rime/wanxiang-lts-zh-hans.gram", byteArrayOf(1, 2, 3))
            store.install(pack, archive)
            File(directory, "public-resources/registry.json").writeText("{\"wanxiang-lts\":")
            assertTrue(store.list().none { it.enabled })
            assertNull(store.acquire(pack.id))
            store.install(pack, archive)
            requireNotNull(store.acquire(pack.id)).close()
            assertTrue(store.list().single { it.pack.id == pack.id }.enabled)
        }
    }

    @Test fun registryRenameFailureDoesNotPublishOrDiscardTheVerifiedBlob() {
        withStore { store, directory ->
            val archive = File(directory, "test.zip")
            val pack = pack(archive, "rime/wanxiang-lts-zh-hans.gram", byteArrayOf(1, 2, 3))
            val registry = File(directory, "public-resources/registry.json").apply { mkdirs() }
            File(registry, "fixture").writeText("Prevent rename onto the nonempty directory")

            assertThrows(java.io.IOException::class.java) { store.install(pack, archive) }
            assertEquals(0L, store.revision)
            assertTrue(File(registry.parentFile, pack.files.single().sha256).isFile)
            assertTrue(registry.deleteRecursively())
            store.install(pack, archive)
            assertEquals(1L, store.revision)
            requireNotNull(store.acquire(pack.id)).close()
        }
    }

    private fun withStore(run: (PublicResourceStore, File) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "resource-test-").toFile()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext() = this
            override fun getNoBackupFilesDir() = directory
        }
        try { run(PublicResourceStore(context), directory) } finally { directory.deleteRecursively() }
    }

    @Test fun atomicInstallRejectsDamageAndKeepsLeasedFilesUntilReadersClose() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "resource-test-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext() = this
            override fun getNoBackupFilesDir() = directory
        }
        try {
            val store = PublicResourceStore(context)
            var signals = 0
            store.onPublished = { signals++ }
            val archive = File(directory, "test.zip")
            val data = "public test model".toByteArray()
            val pack = pack(archive, "rime/wanxiang-lts-zh-hans.gram", data)
            store.install(pack, archive)
            val lease = requireNotNull(store.acquire("wanxiang-lts"))
            val file = File(lease.files.values.single().path)
            assertArrayEquals(data, file.readBytes())
            val damaged = pack(archive, "../outside.gram", data)
            assertThrows(IllegalArgumentException::class.java) { store.install(damaged, archive) }
            assertEquals(1, signals)
            assertArrayEquals(data, file.readBytes())
            store.setEnabled("wanxiang-lts", false)
            assertNull(store.acquire("wanxiang-lts"))
            store.remove("wanxiang-lts")
            assertTrue(file.exists())
            lease.close()
            store.remove("wanxiang-lts")
            assertFalse(file.exists())
            assertFalse(File(directory.parentFile, "outside.gram").exists())
        } finally { directory.deleteRecursively() }
    }

    @Test fun checksumFailureAndCancellationDoNotPublish() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "resource-test-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext() = this
            override fun getNoBackupFilesDir() = directory
        }
        try {
            val store = PublicResourceStore(context)
            val archive = File(directory, "test.zip")
            val pack = pack(archive, "rime/wanxiang-lts-zh-hans.gram", byteArrayOf(1, 2, 3))
            assertThrows(IllegalArgumentException::class.java) { store.install(pack.copy(sha256 = "a".repeat(64)), archive) }
            Thread.currentThread().interrupt()
            try { assertThrows(java.util.concurrent.CancellationException::class.java) { store.install(pack, archive) } }
            finally { Thread.interrupted() }
            assertEquals(0L, store.revision)
        } finally { directory.deleteRecursively() }
    }

    @Test fun missingDuplicateOversizedAndPerFileHashFailuresKeepPreviousPublication() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "resource-test-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext() = this
            override fun getNoBackupFilesDir() = directory
        }
        try {
            val store = PublicResourceStore(context)
            val archive = File(directory, "test.zip")
            val name = "rime/wanxiang-lts-zh-hans.gram"
            val data = byteArrayOf(1, 2, 3)
            val original = pack(archive, name, data)
            store.install(original, archive)
            val spec = original.files.single()
            for (changed in listOf(spec.copy(bytes = 2), spec.copy(sha256 = "b".repeat(64)))) {
                assertThrows(IllegalArgumentException::class.java) {
                    store.install(original.copy(files = listOf(changed)), archive)
                }
            }
            ZipOutputStream(archive.outputStream()).use { }
            assertThrows(IllegalArgumentException::class.java) {
                store.install(original.copy(bytes = archive.length(), sha256 = hash(archive.readBytes())), archive)
            }
            // Build two different equal-length names, then replace both local
            // and central metadata to exercise a duplicate-name ZIP fixture.
            val alias = "rime/wanxiang-lts-zh-hant.gram"
            ZipOutputStream(archive.outputStream()).use { zip ->
                for (entry in listOf(name, alias)) {
                    zip.putNextEntry(ZipEntry(entry)); zip.write(data); zip.closeEntry()
                }
            }
            archive.writeBytes(String(archive.readBytes(), Charsets.ISO_8859_1)
                .replace(alias, name).toByteArray(Charsets.ISO_8859_1))
            assertThrows(IllegalArgumentException::class.java) {
                store.install(original.copy(bytes = archive.length(), sha256 = hash(archive.readBytes())), archive)
            }
            assertEquals(1L, store.revision)
            requireNotNull(store.acquire("wanxiang-lts")).use {
                assertArrayEquals(data, File(it.files.values.single().path).readBytes())
            }
        } finally { directory.deleteRecursively() }
    }

    private fun pack(archive: File, name: String, data: ByteArray): PublicResourcePack {
        ZipOutputStream(archive.outputStream()).use { it.putNextEntry(ZipEntry(name)); it.write(data); it.closeEntry() }
        return PublicResourcePack("wanxiang-lts", "0123456789abcdef", "CC-BY-4.0",
            "https://github.com/yixunfei/zero-fish-input/releases/download/resources-0123456789abcdef/wanxiang-lts-0123456789abcdef.zip",
            archive.length(), hash(archive.readBytes()), listOf(ResourceFileSpec("rime/wanxiang-lts-zh-hans.gram", data.size.toLong(), hash(data))))
    }
    private fun hash(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
}
