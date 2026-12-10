package dev.zeroinput.ime.localmodel

import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ai.api.AiAction
import dev.zeroinput.ai.api.LocalTextRequest
import org.junit.Assert.assertEquals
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
            replay(store, entry, LocalModelTransfer()) { received = it }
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

    private fun replay(store: LocalModelStore, entry: LocalModelEntry, transfer: LocalModelTransfer,
        damaged: LocalModelFile? = null, progress: (Long) -> Unit) {
        val source = checkNotNull(entry.source)
        val reader = LocalModelDownloadTransport { address, start, until, _ ->
            val spec = entry.release.files.single { source.url(it).toString() == address }
            val fixture = fixtureRoot.resolve(spec.name)
            assertEquals(spec.bytes, fixture.length())
            val size = until - start
            require(start >= 0 && until <= spec.bytes && size in 1L..8L * 1024 * 1024)
            val bytes = ByteArray(size.toInt())
            RandomAccessFile(fixture, "r").use { it.seek(start); it.readFully(bytes) }
            if (spec == damaged && start == 0L) bytes[0] = (bytes[0].toInt() xor 1).toByte()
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
}
