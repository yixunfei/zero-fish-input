package dev.zeroinput.ime.localmodel

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.CancellationException

/** Runs the production reader and store with vetted public files and no socket connections. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26)
class LocalModelRangeReplayPlatformTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtureRoot get() = context.noBackupFilesDir.resolve("local-model-cpu-probe")

    @Test fun reviewedCandidatesInstallInOrderAndPreserveTheActiveVersionOnFailure() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("publicModelRangeReplay") == "true")
        val through = arguments.getString("publicModelRangeReplayThrough") ?: "qwen3-0-6b"
        val entries = LocalModelCatalog.entries
        val index = entries.indexOfFirst { it.release.id == through }
        require(index >= 0) { "Unknown reviewed model" }
        for (entry in entries.take(index + 1)) exerciseInstall(entry)
    }

    private fun exerciseInstall(entry: LocalModelEntry) {
        val release = entry.release
        val directory = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "local-model-range-test-").toFile()
        val store = LocalModelStore(directory, listOf(release))
        try {
            val cancelled = LocalModelTransfer()
            assertThrows(CancellationException::class.java) {
                replay(store, entry, cancelled) { if (it >= 8L * 1024 * 1024) cancelled.cancel() }
            }
            assertNull(store.installed(release.id))
            assertEquals(emptyList<File>(), directory.resolve(release.id).listFiles().orEmpty().toList())

            var received = 0L
            replay(store, entry, LocalModelTransfer()) { received = it }
            assertEquals(release.downloadBytes, received)
            val installed = checkNotNull(store.acquire(release.id) { false }).use { it.files }
            assertEquals(release.files.map { it.bytes }, installed.map { it.length() })

            assertThrows(DamagedLocalModel::class.java) {
                replay(store, entry, LocalModelTransfer(), alterFirstByte = true) {}
            }
            val kept = checkNotNull(store.acquire(release.id) { false }).use { it.files }
            assertEquals(installed, kept)
            store.remove(release.id)
            assertNull(store.installed(release.id))
            assertEquals(emptyList<File>(), directory.resolve(release.id).listFiles().orEmpty().toList())
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun replay(store: LocalModelStore, entry: LocalModelEntry, transfer: LocalModelTransfer,
        alterFirstByte: Boolean = false, progress: (Long) -> Unit) {
        val source = checkNotNull(entry.source)
        val reader = LocalModelDownloadTransport { address, start, until, _ ->
            val spec = entry.release.files.single { source.url(it).toString() == address }
            val fixture = fixtureRoot.resolve(spec.name)
            assertEquals(spec.bytes, fixture.length())
            val size = until - start
            require(start >= 0 && until <= spec.bytes && size in 1L..8L * 1024 * 1024)
            val bytes = ByteArray(size.toInt())
            RandomAccessFile(fixture, "r").use { it.seek(start); it.readFully(bytes) }
            if (alterFirstByte && start == 0L) bytes[0] = (bytes[0].toInt() xor 1).toByte()
            LocalModelRangeReply(206, size, bytes.inputStream(), ranges = listOf("bytes $start-${until - 1}/${spec.bytes}"))
        }
        store.install(entry.release, { reader.open(source, it, transfer) }, { files ->
            when (entry.chat) {
                LocalChatTemplate.QWEN3 -> GgufMetadata.verify(files, "qwen3")
                LocalChatTemplate.PHI_4_MINI -> GgufMetadata.verify(files, "phi3")
                null -> Unit
            }
        }, transfer::isStopped, progress)
    }
}
