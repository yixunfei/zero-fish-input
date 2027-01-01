package dev.zeroinput.ime.localmodel

import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ai.api.AiAction
import dev.zeroinput.ai.api.LocalTextRequest
import dev.zeroinput.ime.ZeroInputApplication
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Runs the production reader and store with vetted public files and no socket connections. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26)
class LocalModelRangeReplayPlatformTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val fixtureRoot get() = context.noBackupFilesDir.resolve("local-model-cpu-probe")

    @Test fun reviewedCandidatesInstallInOrderAndPreserveTheActiveVersionOnFailure() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("publicModelRangeReplay") == "true")
        val only = arguments.getString("publicModelRangeReplayOnly")
        val through = arguments.getString("publicModelRangeReplayThrough")
        require(only == null || through == null) { "Select a model or an ordered range" }
        val entries = LocalModelCatalog.entries
        val index = entries.indexOfFirst { it.release.id == (only ?: through ?: "qwen3-0-6b") }
        require(index >= 0) { "Unknown reviewed model" }
        val exerciseInference = arguments.getString("publicModelRangeReplayInference") == "true"
        for (entry in if (only == null) entries.take(index + 1) else listOf(entries[index])) {
            exerciseInstall(entry, exerciseInference)
        }
    }

    // Host-orchestrated by tools/local-models/check-android-interruption.py.
    @Test fun pauseReplacementDuringAReviewedRangeReplay() {
        val directory = interruptionDirectory()
        Files.createDirectory(directory.toPath())
        val entry = speechEntry()
        val store = LocalModelStore(directory, listOf(entry.release))
        val model = directory.resolve(entry.release.id)
        try {
            replay(store, entry, LocalModelTransfer()) {}
            directory.resolve("previous-pointer").writeBytes(model.resolve("active").readBytes())
            directory.resolve("previous-process").writeText(Process.myPid().toString())
            replay(store, entry, LocalModelTransfer()) { transferred ->
                if (transferred >= INTERRUPTION_BYTES) {
                    instrumentation.sendStatus(0, Bundle().apply {
                        putLong("public_replacement_bytes_before_process_stop", transferred)
                    })
                    SystemClock.sleep(45_000)
                    error("Host must stop the app process while the replacement is staged")
                }
            }
            error("Replacement did not reach the interruption checkpoint")
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun restartRecoversVerifiedSpeechAndCanRetryReplacement() {
        val directory = interruptionDirectory()
        val entry = speechEntry()
        val release = entry.release
        val model = directory.resolve(release.id)
        try {
            assertNotEquals(directory.resolve("previous-process").readText().toInt(), Process.myPid())
            val previous = directory.resolve("previous-pointer").readBytes()
            val staged = model.listFiles().orEmpty().single { it.name.startsWith("staging-") }
            assertEquals(INTERRUPTION_BYTES, staged.resolve(release.files.first().name).length())

            val store = LocalModelStore(directory, listOf(release))
            assertEquals(release, store.installed(release.id))
            assertFalse(staged.exists())
            assertArrayEquals(previous, model.resolve("active").readBytes())
            checkNotNull(store.acquire(release.id) { false }).use { old ->
                assertRestoredSpeech(old.files)
                replay(store, entry, LocalModelTransfer()) {}
                checkNotNull(store.acquire(release.id) { false }).use { replacement ->
                    assertNotEquals(old.files.first().parentFile, replacement.files.first().parentFile)
                    assertTrue(old.files.all(File::isFile))
                }
            }
            assertEquals(1, model.listFiles().orEmpty().count { it.name.startsWith("version-") })
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun interruptionDirectory(): File {
        val session = InstrumentationRegistry.getArguments().getString("publicModelInterruptionSession")
        assumeTrue(session != null)
        require(session != null && session.matches(Regex("[a-f0-9]{32}")))
        return context.noBackupFilesDir.resolve("local-model-interruption-$session")
    }

    @Test fun settingsDownloadTranscribesMandarinWithoutFixtureWeights() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("publicSpeechFromSettings") == "true")
        check(!fixtureRoot.resolve("model.int8.onnx").exists() && !fixtureRoot.resolve("tokens.txt").exists())
        val models = (context.applicationContext as ZeroInputApplication).graph.localModels
        val release = speechEntry().release
        checkNotNull(models.store.acquire(release.id) { false }).use {
            assertEquals(release, it.release)
            assertRestoredSpeech(it.files)
        }
    }

    private fun speechEntry(): LocalModelEntry =
        LocalModelCatalog.entries.single { it.release.id == LocalModelCatalog.DICTATION_ID }

    private fun assertRestoredSpeech(files: List<File>) {
        val wave = fixtureRoot.resolve("zh.wav")
        assertEquals(178_988L, wave.length())
        assertEquals("b77f1794fe374a0ba1ee1dc458bfaf9349496cbbfc32780c50ba3c5a7ad8e373",
            java.security.MessageDigest.getInstance("SHA-256").digest(wave.readBytes()).modelHex())
        val samples = readPublicLocalModelPcm(wave)
        val text = DictationCaptureResult.Audio(samples, samples.size).use { audio ->
            SenseVoiceRuntime().transcribe(files, audio, LocalModelExecutor.Task(LocalModelCatalog.DICTATION_ID))
        }
        assertEquals("开放时间早上9点至下午5点。", text)
        assertTrue(samples.all { it == 0.toShort() })
    }

    private fun exerciseInstall(entry: LocalModelEntry, exerciseInference: Boolean) {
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
            val retry = LocalModelStore.Retry(release)
            val socket = LocalModelTransfer()
            assertThrows(ModelSourceUnavailable::class.java) {
                replay(store, entry, socket, retry = retry, onDisconnect = socket::cancel) {}
            }
            assertEquals(0L, retry.bytes)
            assertNull(store.installed(release.id))
            assertTrue(directory.resolve(release.id).listFiles().orEmpty().isEmpty())
            assertThrows(ModelSourceUnavailable::class.java) {
                replay(store, entry, LocalModelTransfer(), retry = retry, onDisconnect = {}) {}
            }
            assertNull(store.installed(release.id))
            assertEquals(interruptedAt(entry), retry.bytes)
            replay(store, entry, LocalModelTransfer(), retry = retry) { received = it }
            assertEquals(0L, retry.bytes)
            assertEquals(release.downloadBytes, received)
            val installed = checkNotNull(store.acquire(release.id) { false }).use { it.files }
            assertEquals(release.files.map { it.bytes }, installed.map { it.length() })

            assertThrows(DamagedLocalModel::class.java) {
                replay(store, entry, LocalModelTransfer(), damaged = release.files.last()) {}
            }
            checkNotNull(store.acquire(release.id) { false }).use { kept ->
                assertEquals(installed, kept.files)
                if (exerciseInference && entry.chat != null) exerciseText(entry, entry.chat, kept.files)
                store.remove(release.id)
                assertNull(store.installed(release.id))
                assertNull(store.acquire(release.id) { false })
                assertTrue(kept.files.all(File::isFile))
            }
            assertEquals(emptyList<File>(), directory.resolve(release.id).listFiles().orEmpty().toList())
            instrumentation.sendStatus(0, Bundle().apply {
                putString("range_replay_model", release.id)
                putLong("range_replay_bytes", received)
            })
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun interruptedAt(entry: LocalModelEntry): Long {
        // An ncnn transfer has one verified graph before the first large binary.
        val files = entry.release.files
        return files.takeWhile { it.bytes <= INTERRUPTION_BYTES }.sumOf { it.bytes } + INTERRUPTION_BYTES
    }

    private fun replay(store: LocalModelStore, entry: LocalModelEntry, transfer: LocalModelTransfer,
        damaged: LocalModelFile? = null, retry: LocalModelStore.Retry = LocalModelStore.Retry(entry.release),
        onDisconnect: (() -> Unit)? = null, progress: (Long) -> Unit) {
        val source = checkNotNull(entry.source)
        val retained = retry.bytes
        val fixtureDir = when (entry.release.id) {
            SpeechModels.TINY -> fixtureRoot.resolve(SpeechModels.TINY)
            NcnnModels.ZH -> fixtureRoot.resolve("zh")
            NcnnModels.BILINGUAL -> fixtureRoot.resolve("zh-en")
            else -> fixtureRoot
        }
        val expected = entry.release.files.filterIndexed { i, _ ->
            entry.release.files.take(i + 1).sumOf { it.bytes } > retained
        }
        // Keep the public fixture inside one reuse window, independent of emulator speed.
        val origins = entry.release.files.associateBy { source.url(it).toString() }
        val assets = mutableMapOf<String, LocalModelFile>()
        val reader = LocalModelDownloadTransport(nanoTime = { 0L }, utcNow = { java.time.Instant.EPOCH }) { address, start, until, _ ->
            val origin = origins[address]
            if (source.directOnly) {
                val direct = checkNotNull(origin)
                if (assets.isEmpty()) {
                    val preceding = entry.release.files.takeWhile { it != direct }.sumOf { it.bytes }
                    assertEquals(retained, preceding + start)
                }
                assets[address] = direct
            } else if (origin != null) {
                if (assets.isEmpty()) {
                    val preceding = entry.release.files.takeWhile { it != origin }.sumOf { it.bytes }
                    assertEquals(retained, preceding + start)
                }
                val asset = "https://release-assets.githubusercontent.com/github-production-release-asset/" +
                    "1358954728/${java.util.UUID.nameUUIDFromBytes(origin.name.toByteArray())}?se=1970-01-01T00:45:00Z"
                assertNull(assets.put(asset, origin))
                return@LocalModelDownloadTransport LocalModelRangeReply(
                    302, 0, byteArrayOf().inputStream(), locations = listOf(asset),
                )
            }
            val spec = assets.getValue(address)
            if (onDisconnect != null && start == INTERRUPTION_BYTES) {
                onDisconnect()
                throw java.io.IOException("Interrupted fixture connection")
            }
            val fixture = fixtureDir.resolve(spec.name)
            assertEquals(spec.bytes, fixture.length())
            val size = until - start
            require(start >= 0 && until <= spec.bytes && size in 1L..8L * 1024 * 1024)
            val bytes = ByteArray(size.toInt())
            RandomAccessFile(fixture, "r").use { it.seek(start); it.readFully(bytes) }
            if (spec == damaged && start == 0L) bytes[0] = (bytes[0].toInt() xor 1).toByte()
            LocalModelRangeReply(206, size, bytes.inputStream(), ranges = listOf("bytes $start-${until - 1}/${spec.bytes}"))
        }
        store.download(retry, transfer, { spec, offset -> reader.open(source, spec, transfer, offset) }, { files ->
            when (entry.chat) {
                LocalChatTemplate.QWEN3 -> GgufMetadata.verify(files, "qwen3")
                LocalChatTemplate.PHI_4_MINI -> GgufMetadata.verify(files, "phi3")
                null -> Unit
            }
        }, progress)
        assertEquals(expected.toSet(), assets.values.toSet())
    }

    private fun exerciseText(entry: LocalModelEntry, template: LocalChatTemplate, files: List<File>) {
        val id = entry.release.id
        val model = files.first()
        val runtime = LlamaTextRuntime()
        val question = LocalTextRequest(id, AiAction.ASK, "What is the capital of France?")
        val answer = runtime.generate(model, template, question, LocalModelExecutor.Task(id))
        assertTrue(answer?.contains("Paris", ignoreCase = true) == true)

        val task = LocalModelExecutor.Task(id)
        val prompt = LocalTextRequest(id, AiAction.ASK, "Write a numbered list of 100 animals with a sentence about each.")
        val result = FutureTask { runtime.generate(model, template, prompt, task) }
        Thread(result, "public-model-cancellation-probe").start()
        try {
            awaitMappedModel(files.last(), timeoutMillis = 60_000)
            val cancelledAt = SystemClock.elapsedRealtime()
            task.cancel()
            assertNull(result.get(25, TimeUnit.SECONDS))
            instrumentation.sendStatus(0, Bundle().apply {
                putString("cancelled_model", id)
                putLong("cancel_to_native_release_ms", SystemClock.elapsedRealtime() - cancelledAt)
            })
        } finally {
            task.cancel()
            if (!result.isDone) result.get(25, TimeUnit.SECONDS)
        }
    }

    private companion object {
        const val INTERRUPTION_BYTES = 8L * 1024 * 1024
    }
}
