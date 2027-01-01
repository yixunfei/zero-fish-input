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
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class LocalModelStoreTest {
    @get:Rule val temp = TemporaryFolder()

    private val weights = "synthetic weights".toByteArray()
    private val altered = "synthetic weight!".toByteArray()

    @Test fun failedCleanupAfterUnpublishingCanBeRetriedEvenWhenThereIsNoActivePointer() {
        val release = gguf(weights)
        val id = release.id
        for (wrapped in listOf(false, true)) {
            val root = temp.newFolder()
            val marker = root.resolve("$id/active")
            val store = LocalModelStore(root, listOf(release), deletePath = { path ->
                if (path.fileName.toString() == release.files.single().name) {
                    assertFalse(marker.exists())
                    if (wrapped) throw UncheckedIOException(IOException())
                    throw IOException()
                }
                Files.deleteIfExists(path)
            })
            install(store, release, weights)
            val weightsFile = checkNotNull(store.acquire(id) { false }).use { it.files.single() }
            assertEquals(LocalModelStore.Cleanup.FAILED, store.remove(id))
            assertTrue(weightsFile.isFile)
            assertFalse(marker.exists())
            assertNull(store.acquire(id) { false })
            assertEquals(LocalModelStore.Cleanup.FAILED, store.status(id).cleanup)

            var blocked = true
            val reopened = LocalModelStore(root, listOf(release), deletePath = { path ->
                if (blocked) throw IOException()
                Files.deleteIfExists(path)
            })
            assertEquals(LocalModelStore.Cleanup.FAILED, reopened.status(id).cleanup)
            blocked = false
            assertEquals(LocalModelStore.Cleanup.COMPLETE, reopened.remove(id))
            assertFalse(checkNotNull(weightsFile.parentFile).exists())
            assertEquals(LocalModelStore.Status(null, false), reopened.status(id))
        }
    }

    @Test fun lastReaderDistinguishesDeferredRemovalFromFailedCleanupAndNotifiesOnlyOnce() {
        val release = gguf(weights)
        val id = release.id
        val root = temp.newFolder()
        var updates = 0
        var blocked = false
        val store = LocalModelStore(root, listOf(release), cleanupChanged = { updates++ }, deletePath = { path ->
            if (blocked) throw IOException()
            Files.deleteIfExists(path)
        })
        install(store, release, weights)
        val first = checkNotNull(store.acquire(id) { false })
        val last = checkNotNull(store.acquire(id) { false })
        val file = first.files.single()
        blocked = true
        assertEquals(LocalModelStore.Cleanup.WAITING_FOR_READERS, store.remove(id))
        assertNull(store.acquire(id) { false })
        first.close()
        assertEquals(0, updates)
        assertTrue(file.isFile)
        last.close()
        last.close()
        assertEquals(1, updates)
        assertEquals(LocalModelStore.Cleanup.FAILED, store.status(id).cleanup)
        assertTrue(file.exists())
        blocked = false
        assertEquals(LocalModelStore.Cleanup.COMPLETE, store.remove(id))
        assertFalse(file.exists())
    }

    @Test fun voiceStartupReusesOnlyTheCheckedVersionAndDecodeStillRequiresEveryDigest() {
        val files = listOf(spec("model.int8.onnx", weights), spec("tokens.txt", weights))
        val speech = LocalModelRelease("voice", LocalModelFormat.SENSE_VOICE_INT8, 2L * weights.size, "b".repeat(64), files)
        val root = temp.newFolder()
        val store = LocalModelStore(root, listOf(speech))
        fun install() = store.install(speech, { weights.inputStream() }, {}, { false }, {})
        install()
        val old = checkNotNull(store.acquireForRecording("voice") { false })
        assertTrue(old.needsDigest)
        val cold = LocalModelStore(root, listOf(speech))
        checkNotNull(cold.acquireForRecording("voice") { false }).use { assertFalse(it.needsDigest) }
        checkNotNull(cold.acquireForRecording("voice") { false }).use { assertTrue(it.needsDigest) }
        val table = old.files.last()
        val time = java.nio.file.Files.getLastModifiedTime(table.toPath())
        table.writeBytes(altered)
        java.nio.file.Files.setLastModifiedTime(table.toPath(), time)
        assertNull(store.acquire("voice") { false })
        assertNull(store.acquireForRecording("voice") { false })
        install()
        checkNotNull(store.acquireForRecording("voice") { false }).use {
            assertNotEquals(old.files, it.files)
            assertTrue(it.needsDigest)
        }
        old.close()
        store.remove("voice")
        assertNull(store.acquireForRecording("voice") { false })
    }

    @Test fun cancellationInTheTokenArrayStopsBeforeTheTruncatedTailAndReleasesTheInstallSlot() {
        val data = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(data).use { out ->
            fun int(value: Int) = out.writeInt(Integer.reverseBytes(value))
            fun long(value: Long) = out.writeLong(java.lang.Long.reverseBytes(value))
            fun string(value: String) { long(value.length.toLong()); out.writeBytes(value) }
            out.writeBytes("GGUF")
            int(3)
            long(1)
            long(3)
            string("general.architecture"); int(8); string("qwen3")
            string("general.file_type"); int(4); int(15)
            string("tokenizer.ggml.tokens"); int(9); int(8); long(500_000)
            repeat(1024) { string("fixture") }
        }
        val interrupted = data.toByteArray()
        val release = gguf(interrupted)
        val next = gguf(weights)
        val root = temp.newFolder()
        val store = LocalModelStore(root, listOf(release, next))
        val task = LocalModelTransfer()
        val retry = LocalModelStore.Retry(release)
        var polls = 0
        assertThrows(CancellationException::class.java) {
            store.download(retry, task, { _, _ -> interrupted.inputStream() }, { files ->
                GgufMetadata.verify(files, "qwen3") {
                    if (++polls == 7) task.cancel()
                    task.checkActive()
                }
            }, {})
        }
        assertEquals(7, polls)
        assertEquals(0L, retry.bytes)
        assertNull(store.installed(release.id))
        assertTrue(root.resolve(release.id).listFiles().orEmpty().isEmpty())
        install(store, next, weights)
        assertEquals(next, store.installed(next.id))
    }

    @Test fun cancelledMetadataReadDoesNotOpenAnotherShard() {
        val first = temp.newFile()
        java.io.DataOutputStream(first.outputStream()).use {
            it.writeBytes("GGUF")
            it.writeInt(Integer.reverseBytes(3))
            repeat(2) { _ -> it.writeLong(java.lang.Long.reverseBytes(1)) }
            it.writeLong(java.lang.Long.reverseBytes(1))
            it.writeBytes("a")
            it.writeInt(0)
            it.writeByte(0)
        }
        var polls = 0
        assertThrows(CancellationException::class.java) {
            GgufMetadata.verify(listOf(first, temp.root.resolve("absent.gguf")), "qwen3") {
                if (++polls == 3) throw CancellationException()
            }
        }
    }

    private fun pause(store: LocalModelStore, retry: LocalModelStore.Retry) {
        val release = retry.release
        assertThrows(ModelSourceUnavailable::class.java) {
            store.download(retry, LocalModelTransfer(), { file, offset ->
                assertEquals(0L, offset)
                if (file != release.files.last()) weights.inputStream()
                else object : java.io.ByteArrayInputStream(weights, 0, 5) {
                    override fun read(bytes: ByteArray, start: Int, length: Int): Int {
                        if (available() == 0) throw ModelSourceUnavailable()
                        return super.read(bytes, start, length)
                    }
                }
            }, {}, {})
        }
        assertEquals(release.installedBytes - weights.size + 5, retry.bytes)
    }

    @Test fun retryingDiscardPreservesTheInstalledVersionAndANewerResumableDownload() {
        val root = temp.newFolder()
        val current = gguf(altered)
        val release = gguf(weights)
        val id = current.id
        var blocked = true
        val store = LocalModelStore(root, listOf(current, release), deletePath = { path ->
            if (blocked) throw IOException()
            Files.deleteIfExists(path)
        })
        install(store, current, altered)
        val discarded = LocalModelStore.Retry(release)
        pause(store, discarded)
        val abandoned = root.resolve(id).listFiles().orEmpty().single { it.name.startsWith("staging-") }
        discarded.revoke()
        store.discardRevoked()
        assertEquals(0L, discarded.bytes)
        assertTrue(abandoned.isDirectory)
        assertTrue(store.status(id).stagingCleanupFailed)
        assertEquals(LocalModelStore.Cleanup.COMPLETE, store.status(id).cleanup)
        val newer = LocalModelStore.Retry(release)
        pause(store, newer)
        blocked = false
        store.retryStagingCleanup(id)
        assertFalse(abandoned.exists())
        assertEquals(LocalModelStore.Status(current, false), store.status(id))
        assertEquals(5L, newer.bytes)
        store.acquire(id) { false }.use { assertEquals(current, it?.release) }
        store.download(newer, LocalModelTransfer(), { _, offset ->
            assertEquals(5L, offset)
            weights.inputStream(5, weights.size - 5)
        }, {}, {})
        assertEquals(release, store.installed(id))
    }

    @Test fun cancelledDownloadCleanupCanBeRetriedWhileAnotherInstallIsVerifyingItsFiles() {
        val root = temp.newFolder()
        val release = gguf(weights)
        val id = release.id
        var blocked = true
        val store = LocalModelStore(root, listOf(release), deletePath = { path ->
            if (blocked) throw UncheckedIOException(IOException())
            Files.deleteIfExists(path)
        })
        val task = LocalModelTransfer()
        assertThrows(CancellationException::class.java) {
            store.download(LocalModelStore.Retry(release), task, { _, _ -> weights.inputStream() }, {}, { task.cancel() })
        }
        assertTrue(store.status(id).stagingCleanupFailed)
        val abandoned = root.resolve(id).listFiles().orEmpty().single()
        blocked = false
        install(store, release, weights) { files ->
            store.retryStagingCleanup(id)
            assertFalse(abandoned.exists())
            assertTrue(files.single().isFile)
        }
        assertEquals(LocalModelStore.Status(release, false), store.status(id))
    }

    @Test fun startupReportsPartialCleanupFailureAndOnlyRetriesRecognizedStagingNames() {
        val root = temp.newFolder()
        val release = gguf(weights)
        val id = release.id
        val abandoned = root.resolve("$id/staging-aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
        val unrelated = root.resolve("$id/staging-unrelated")
        assertTrue(abandoned.mkdirs())
        assertTrue(unrelated.mkdir())
        var blocked = true
        val store = LocalModelStore(root, listOf(release), deletePath = { path ->
            if (blocked) throw IOException()
            Files.deleteIfExists(path)
        })
        assertTrue(store.status(id).stagingCleanupFailed)
        store.retryStagingCleanup(id)
        assertTrue(store.status(id).stagingCleanupFailed)
        blocked = false
        store.retryStagingCleanup(id)
        assertEquals(LocalModelStore.Status(null, false), store.status(id))
        assertFalse(abandoned.exists())
        assertTrue(unrelated.exists())
    }

    @Test fun samePageRetryRechecksEarlierShardsAndRequestsOnlyTheMissingBytes() {
        val files = (1..2).map { spec("Model-Q4_K_M-0000$it-of-00002.gguf", weights) }
        val release = LocalModelRelease("text", LocalModelFormat.GGUF_Q4_K_M, 2L * weights.size, "a".repeat(64), files)
        val retry = LocalModelStore.Retry(release)
        var space = release.installedBytes
        val store = LocalModelStore(temp.newFolder(), listOf(release)) { space }
        pause(store, retry)
        assertNull(store.installed(release.id))
        space -= retry.bytes
        val progress = mutableListOf<Long>()
        store.download(retry, LocalModelTransfer(), { file, from ->
            assertEquals(files.last(), file)
            assertEquals(5L, from)
            weights.inputStream(5, weights.size - 5)
        }, { assertEquals(files.map { it.name }, it.map(File::getName)) }, { progress += it })
        assertEquals(listOf(release.installedBytes), progress)
        assertEquals(0L, retry.bytes)
        store.acquire(release.id) { false }.use { assertEquals(release, it?.release) }
    }

    @Test fun tamperedPrefixOrRejectedRangeClearsThePartialAndKeepsTheInstalledVersion() {
        val current = gguf(altered)
        val release = gguf(weights)
        val root = temp.newFolder()
        val store = LocalModelStore(root, listOf(current, release))
        install(store, current, altered)
        val retry = LocalModelStore.Retry(release)
        pause(store, retry)
        val dir = root.resolve(release.id)
        val partial = dir.listFiles().orEmpty().single { it.name.startsWith("staging-") }
        partial.resolve(release.files.single().name).writeBytes(ByteArray(5))
        assertThrows(DamagedLocalModel::class.java) {
            store.download(retry, LocalModelTransfer(), { _, _ -> weights.inputStream(5, weights.size - 5) }, {}, {})
        }
        assertEquals(0L, retry.bytes)
        assertFalse(partial.exists())
        pause(store, retry)
        assertThrows(UnverifiedModelResponse::class.java) {
            store.download(retry, LocalModelTransfer(), { _, _ -> throw UnverifiedModelResponse() }, {}, {})
        }
        assertEquals(0L, retry.bytes)
        assertEquals(current, store.installed(current.id))
    }

    @Test fun cancellationRemovalAndPageExitPreventLateRetention() {
        val release = gguf(weights)
        for (action in listOf("cancel", "remove", "leave")) {
            val root = temp.newFolder()
            val store = LocalModelStore(root, listOf(release))
            val retry = LocalModelStore.Retry(release)
            pause(store, retry)
            val task = LocalModelTransfer()
            assertThrows(CancellationException::class.java) {
                store.download(retry, task, { _, _ -> weights.inputStream(5, weights.size - 5) }, {}, {
                    when (action) {
                        "cancel" -> task.cancel()
                        "remove" -> store.remove(release.id)
                        else -> retry.revoke()
                    }
                })
            }
            assertEquals(0L, retry.bytes)
            assertNull(store.installed(release.id))
            assertTrue(root.resolve(release.id).listFiles().orEmpty().isEmpty())
        }
    }

    @Test fun cancelledReadCannotLeaveResumableBytesWhenTheSocketReportsFailure() {
        for (error in listOf(ModelSourceUnavailable(), ModelSourceTimeout())) {
            val current = gguf(altered)
            val release = gguf(weights)
            val root = temp.newFolder()
            val store = LocalModelStore(root, listOf(current, release))
            install(store, current, altered)
            val retry = LocalModelStore.Retry(release)
            pause(store, retry)
            val task = LocalModelTransfer()
            assertThrows(error.javaClass) {
                store.download(retry, task, { _, offset ->
                    assertEquals(5L, offset)
                    object : java.io.ByteArrayInputStream(weights, offset.toInt(), 3) {
                        override fun read(bytes: ByteArray, start: Int, length: Int): Int {
                            if (available() > 0) return super.read(bytes, start, length)
                            // A cancelled OkHttp call can wake the reader with an I/O failure.
                            task.cancel()
                            throw error
                        }
                    }
                }, { error("Unexpected verification") }, {})
            }
            assertEquals(0L, retry.bytes)
            assertFalse(root.resolve(release.id).listFiles().orEmpty().any { it.name.startsWith("staging-") })
            store.acquire(current.id) { false }.use { assertEquals(current, it?.release) }
        }
    }

    @Test fun deadlineWithoutManualCancellationStillAllowsConfirmedResume() {
        val release = gguf(weights)
        val store = LocalModelStore(temp.newFolder(), listOf(release))
        val retry = LocalModelStore.Retry(release)
        var now = 0L
        val task = LocalModelTransfer { now }
        assertThrows(CancellationException::class.java) {
            store.download(retry, task, { _, _ -> weights.inputStream(0, 5) }, {}, {
                now = java.util.concurrent.TimeUnit.MINUTES.toNanos(45)
            })
        }
        assertTrue(task.hasTimedOut())
        assertEquals(5L, retry.bytes)
        store.download(retry, LocalModelTransfer(), { _, offset ->
            assertEquals(5L, offset)
            weights.inputStream(5, weights.size - 5)
        }, {}, {})
        assertEquals(0L, retry.bytes)
        store.acquire(release.id) { false }.use { assertEquals(release, it?.release) }
    }

    @Test fun onlyTheOriginalRowCanResumeAndAbandonedStagingCannotSurviveRecovery() {
        val release = gguf(weights)
        val root = temp.newFolder()
        val store = LocalModelStore(root, listOf(release))
        val first = LocalModelStore.Retry(release)
        pause(store, first)
        val next = LocalModelStore.Retry(release)
        pause(store, next)
        assertEquals(0L, first.bytes)
        first.revoke()
        store.discardRevoked()
        assertEquals(5L, next.bytes)
        next.revoke()
        store.discardRevoked()
        assertTrue(root.resolve(release.id).listFiles().orEmpty().isEmpty())
        assertThrows(CancellationException::class.java) {
            store.download(next, LocalModelTransfer(), { _, _ -> error("Revoked page") }, {}, {})
        }
        pause(store, LocalModelStore.Retry(release))
        val fresh = LocalModelStore(root, listOf(release))
        assertNull(fresh.installed(release.id))
        assertTrue(root.resolve(release.id).listFiles().orEmpty().isEmpty())
    }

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

    @Test fun refreshDetectsIncompleteShardsAndRequiresVerificationAfterRepair() {
        val files = (1..2).map { spec("Model-Q4_K_M-0000$it-of-00002.gguf", weights) }
        val release = LocalModelRelease("text", LocalModelFormat.GGUF_Q4_K_M, 2L * weights.size, "a".repeat(64), files)
        val root = temp.newFolder()
        val store = LocalModelStore(root, listOf(release))
        install(store, release, weights)
        val last = checkNotNull(store.acquire(release.id) { false }).use { it.files.last() }
        last.writeBytes(weights.copyOf(3))
        val reopened = LocalModelStore(root, listOf(release))
        val damaged = LocalModelStore.Status(release, true)
        assertEquals(damaged, reopened.status(release.id))
        assertEquals(3L, last.length())
        last.writeBytes(weights)
        assertEquals(damaged, reopened.status(release.id))
        assertThrows(CancellationException::class.java) { reopened.acquire(release.id) { true } }
        assertEquals(damaged, reopened.status(release.id))
        checkNotNull(reopened.acquire(release.id) { false }).close()
        assertFalse(reopened.status(release.id).failedCheck)
        assertTrue(last.delete())
        assertEquals(damaged, reopened.status(release.id))
        assertTrue(last.mkdir())
        assertEquals(damaged, LocalModelStore(root, listOf(release)).status(release.id))
        install(reopened, release, weights)
        assertFalse(reopened.status(release.id).failedCheck)
        assertFalse(last.exists())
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
