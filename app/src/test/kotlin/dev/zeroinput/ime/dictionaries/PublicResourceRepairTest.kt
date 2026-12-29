package dev.zeroinput.ime.dictionaries

import android.app.Application
import android.content.ContextWrapper
import dev.zeroinput.languagepack.PublicResourcePack
import dev.zeroinput.languagepack.PublicResourceStore
import dev.zeroinput.languagepack.ResourceFileSpec
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PublicResourceRepairTest {
    @get:Rule val directory = TemporaryFolder()
    private val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getApplicationContext() = this
        override fun getNoBackupFilesDir() = directory.root
    }
    private val store by lazy { PublicResourceStore(context) }
    private val root get() = File(directory.root, "public-resources")

    @Test fun missingMultiFileDownloadNeedsRepairEvenWhenTheApkHasItsOwnCopy() {
        val pack = store.bundledCatalog().single { it.id == "mini-int8" }
        root.mkdirs()
        File(root, "registry.json").writeText(
            JSONObject().put(pack.id, JSONObject().put("pack", pack.json()).put("enabled", true)).toString())
        val status = store.list().single { it.pack.id == pack.id }
        assertFalse(status.downloaded)
        assertTrue(status.damaged)
        assertFalse(status.isCurrent(pack))
        assertFalse(status.copy(bundled = true).isCurrent(pack))
        assertTrue(status.copy(bundled = true, damaged = false).isCurrent(pack))
        assertTrue(File(root, "registry.json").exists())
    }

    @Test fun aSingleMissingBlobPreventsACompleteHandwritingStatus() {
        val original = store.bundledCatalog().single { it.id == "handwriting" }
        root.mkdirs()
        val records = original.files.mapIndexed { index, spec ->
            if (spec.name.endsWith(".onnx")) spec
            else {
                val bytes = byteArrayOf(index.toByte())
                val digest = hash(bytes)
                File(root, digest).writeBytes(bytes)
                spec.copy(bytes = 1, sha256 = digest)
            }
        }
        val pack = original.copy(files = records.reversed())
        File(root, "registry.json").writeText(
            JSONObject().put(pack.id, JSONObject().put("pack", pack.json()).put("enabled", true)).toString())
        val status = store.status(pack.id)
        assertTrue(status.damaged)
        assertFalse(status.available)
        assertFalse(status.isCurrent(pack))
        assertEquals(status, store.list().single { it.pack.id == pack.id })
    }

    @Test fun updatingOrRepairingADisabledDownloadPreservesTheSwitch() {
        val archive = directory.newFile("sample.zip")
        val first = samplePack(archive, byteArrayOf(1))
        store.install(first, archive)
        assertTrue(store.status(first.id).enabled)
        store.setEnabled(first.id, false)

        val updated = samplePack(archive, byteArrayOf(2), "fedcba9876543210")
        store.install(updated, archive)
        assertTrue(store.status(first.id).isCurrent(updated))
        assertFalse(store.status(first.id).enabled)
        assertNull(store.acquire(first.id))

        assertTrue(File(root, updated.files.single().sha256).delete())
        assertTrue(store.status(first.id).damaged)
        store.install(updated, archive)
        assertTrue(store.status(first.id).isCurrent(updated))
        assertFalse(store.status(first.id).enabled)
        assertNull(store.acquire(first.id))
        store.setEnabled(first.id, true)
        requireNotNull(store.acquire(first.id)).close()
    }

    @Test fun explicitReinstallAfterRemovalOrRegistryDamageStillEnablesTheVerifiedPack() {
        val archive = directory.newFile("sample.zip")
        val pack = samplePack(archive, byteArrayOf(3))
        store.install(pack, archive)
        store.remove(pack.id)
        store.install(pack, archive)
        assertTrue(store.status(pack.id).enabled)
        File(root, "registry.json").writeText("{")
        assertTrue(store.list().none { it.enabled })
        store.install(pack, archive)
        assertEquals(listOf(pack), store.list().filter { it.enabled }.map { it.pack })
    }

    private fun samplePack(archive: File, data: ByteArray, version: String = "0123456789abcdef"): PublicResourcePack {
        val name = "rime/wanxiang-lts-zh-hans.gram"
        ZipOutputStream(archive.outputStream()).use {
            it.putNextEntry(ZipEntry(name))
            it.write(data)
            it.closeEntry()
        }
        return PublicResourcePack("wanxiang-lts", version, "CC-BY-4.0",
            "https://github.com/yixunfei/zero-fish-input/releases/download/resources-$version/wanxiang-lts-$version.zip",
            archive.length(), hash(archive.readBytes()), listOf(ResourceFileSpec(name, data.size.toLong(), hash(data))))
    }

    @Test fun interruptedRepairDoesNotHideDamageAndVerifiedReinstallationAllowsAcquisition() {
        val archive = directory.newFile("sample.zip")
        val data = byteArrayOf(42, 12, 33)
        val pack = samplePack(archive, data)
        val name = pack.files.single().name
        val blob = File(root, hash(data))
        fun status() = store.list().single { it.pack.id == pack.id }
        store.install(pack, archive)
        for (missing in listOf(true, false)) {
            assertTrue(status().isCurrent(pack))
            if (missing) assertTrue(blob.delete()) else blob.writeBytes(ByteArray(data.size))
            assertThrows(IllegalStateException::class.java) { store.acquire(pack.id) }
            assertFalse(status().downloaded)
            assertFalse(status().isCurrent(pack))
            val revision = store.revision
            Thread.currentThread().interrupt()
            try {
                assertThrows(CancellationException::class.java) { store.install(pack, archive) }
            } finally {
                Thread.interrupted()
            }
            assertEquals(revision, store.revision)
            assertTrue(status().damaged)
            store.install(pack, archive)
            assertTrue(status().downloaded)
            requireNotNull(store.acquire(pack.id)).use { assertArrayEquals(data, File(it.files.getValue(name).path).readBytes()) }
        }
    }

    private fun hash(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
}
