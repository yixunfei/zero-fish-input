package dev.zeroinput.ime.localmodel

import dev.zeroinput.ime.download.GitHubRoute
import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import dev.zeroinput.ai.api.AiProviderError
import dev.zeroinput.ai.api.AiRequestHandle
import dev.zeroinput.ai.api.AiStreamEvent
import dev.zeroinput.ai.api.LocalTextGenerator
import dev.zeroinput.ai.api.LocalTextRequest
import dev.zeroinput.ime.BuildConfig
import dev.zeroinput.ime.concurrency.BoundedExecutors
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal data class LocalModelEntry(
    val name: String,
    val release: LocalModelRelease,
    val chat: LocalChatTemplate?,
    val source: LocalModelSource?,
    val openForDownloads: Boolean,
    val parameterCount: Long?,
    val modelCard: String,
    val recommendedRamGb: Int?,
    val upstreamWeights: LocalModelWeightOrigin,
    val previousReleases: List<LocalModelRelease> = emptyList(),
) {
    init {
        require(if (chat == null) recommendedRamGb == null else recommendedRamGb != null && recommendedRamGb > 0)
        require(previousReleases.all { it.id == release.id && it.format == release.format &&
            it.inferenceContractSha256 == release.inferenceContractSha256 })
    }
}

/** Identifies the upstream quantization for files distributed by the project. */
internal data class LocalModelWeightOrigin(val repository: String, val revision: String) {
    init {
        require(repository.matches(Regex("[A-Za-z0-9-]+/[A-Za-z0-9._-]+")))
        require(revision.matches(Regex("[a-f0-9]{40}")))
    }
}

internal object LocalModelCatalog {
    const val DICTATION_ID = "sensevoice-small-2024"
    const val QWEN_06_ID = "qwen3-0-6b"
    const val QWEN_17_ID = "qwen3-1-7b"

    val entries = listOf(
        LocalModelEntry("SenseVoiceSmall", LocalModelRelease(
            DICTATION_ID, LocalModelFormat.SENSE_VOICE_INT8, 239_549_735,
            digest("sensevoice-2024/ort-1.26.0/fbank-1.22.3/16000/hamming/80/lfr7x6/auto/itn/ctc-v1"),
            listOf(
                LocalModelFile("model.int8.onnx", 239_233_841, "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"),
                LocalModelFile("tokens.txt", 315_894, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"),
            ),
        ), null, LocalModelSource(LocalModelSource.SMALL_MODELS, LocalModelLicense.FUN_ASR_1_1),
            openForDownloads = true,
            upstreamWeights = LocalModelWeightOrigin("csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17",
                "2365baeacb507f821a0c8120fcee3d484dba7a07"),
            parameterCount = 234_000_000, modelCard = "https://huggingface.co/FunAudioLLM/SenseVoiceSmall",
            recommendedRamGb = null),
        qwen("0.6B", QWEN_06_ID, 600_000_000, 396_705_472, "ac2d97712095a558e31573f62f466a3f9d93990898b0ec79d7c974c1780d524a",
            "50968a4468ef4233ed78cd7c3de230dd1d61a56b", recommendedRamGb = 4, projectTag = LocalModelSource.SMALL_MODELS),
        qwen("1.7B", QWEN_17_ID, 1_700_000_000, 1_107_409_472, "b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897",
            "d7f544eead698dbd1f15126ef60b45a1e1933222", recommendedRamGb = 6, projectTag = LocalModelSource.QWEN_17),
        LocalModelEntry("Phi-4-mini-instruct", LocalModelRelease(
            "phi-4-mini-instruct", LocalModelFormat.GGUF_Q4_K_M, 2_491_874_464,
            digest("llama.cpp-c45f89d5516221e51eef93e467e3bec6eb811994/phi4-mini-chat-v3/2048/1536/256/greedy"),
            listOf(
                LocalModelFile("Phi-4-mini-instruct-Q4_K_M-00001-of-00002.gguf", 1_807_023_424,
                    "aed9360aa53314dfd2dddec5ac30f33a4a7ce8515585155c178f2812bb1850ee"),
                LocalModelFile("Phi-4-mini-instruct-Q4_K_M-00002-of-00002.gguf", 684_851_040,
                    "1c4a039e28a78081450eda6974d3e9af827bab82f7b8b9be0cf1e5171747973c"),
            ),
        ), LocalChatTemplate.PHI_4_MINI, source = LocalModelSource(LocalModelSource.SPLIT_MODELS, LocalModelLicense.MIT), openForDownloads = BuildConfig.DEBUG,
            parameterCount = 3_800_000_000, modelCard = "https://huggingface.co/microsoft/Phi-4-mini-instruct",
            recommendedRamGb = 8,
            upstreamWeights = LocalModelWeightOrigin("unsloth/Phi-4-mini-instruct-GGUF", "78eb92a46fc37e6b524df991ed9aca9bc6aa7b80")),
        LocalModelEntry("Qwen3-4B", LocalModelRelease(
            "qwen3-4b", LocalModelFormat.GGUF_Q4_K_M, 2_497_280_448,
            digest(QWEN_CHAT_CONTRACT),
            listOf(
                LocalModelFile("Qwen3-4B-Q4_K_M-00001-of-00002.gguf", 1_794_859_168,
                    "8aa6f4943297ed4411872827b794d72b66f0ef718f6c9a85cba4c04eedb494e9"),
                LocalModelFile("Qwen3-4B-Q4_K_M-00002-of-00002.gguf", 702_421_280,
                    "897ed51c3fda8b719bd2601da7b76bdf28cf4cf883538e11539d8f5b65d0db91"),
            ),
        ), LocalChatTemplate.QWEN3, source = LocalModelSource(LocalModelSource.SPLIT_MODELS, LocalModelLicense.APACHE_2), openForDownloads = BuildConfig.DEBUG,
            parameterCount = 4_000_000_000, modelCard = "https://huggingface.co/Qwen/Qwen3-4B",
            recommendedRamGb = 8,
            upstreamWeights = LocalModelWeightOrigin("Qwen/Qwen3-4B-GGUF", "bc640142c66e1fdd12af0bd68f40445458f3869b")),
    ) + NcnnModels.profiles.map { it.entry() } + SpeechModels.entries()

    val speech = entries.filter { it.chat == null }
    fun speechModel(id: String) = speech.singleOrNull { it.release.id == SpeechModels.installation(id) }

    private fun qwen(
        size: String, id: String, parameterCount: Long, bytes: Long, hash: String, revision: String,
        recommendedRamGb: Int, projectTag: String,
    ): LocalModelEntry {
        val name = "Qwen3-$size"
        val repository = "unsloth/$name-GGUF"
        val source = LocalModelSource(projectTag, LocalModelLicense.APACHE_2)
        return LocalModelEntry(name, LocalModelRelease(id, LocalModelFormat.GGUF_Q4_K_M, bytes,
            digest(QWEN_CHAT_CONTRACT),
            listOf(LocalModelFile("$name-Q4_K_M.gguf", bytes, hash)),
        ), LocalChatTemplate.QWEN3, source,
            openForDownloads = BuildConfig.DEBUG && id in setOf(QWEN_06_ID, QWEN_17_ID),
            parameterCount = parameterCount, modelCard = "https://huggingface.co/Qwen/$name",
            recommendedRamGb = recommendedRamGb,
            upstreamWeights = LocalModelWeightOrigin(repository, revision))
    }

    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.US_ASCII)).modelHex()

    private const val QWEN_CHAT_CONTRACT = "llama.cpp-c45f89d5516221e51eef93e467e3bec6eb811994/qwen3-chatml-v3/2048/1536/256/greedy"
}

/** App-scoped owner for public model files and the single local inference worker. */
internal class LocalModels(
    context: Context,
    createStore: (File, List<LocalModelRelease>, () -> Unit) -> LocalModelStore = { root, releases, changed ->
        LocalModelStore(root, releases, cleanupChanged = changed)
    },
    private val isLowMemory: () -> Boolean = { systemLowMemory(context) },
) : LocalTextGenerator, AutoCloseable {
    private val application = context.applicationContext
    private val catalog = LocalModelCatalog.entries.associateBy { it.release.id }
    val store by lazy {
        createStore(File(context.noBackupFilesDir, "local-models"),
            catalog.values.flatMap { listOf(it.release) + it.previousReleases }, ::refresh)
    }
    private val installations = AtomicReference<Map<String, LocalModelStore.Status>>(emptyMap())
    // Storage can be busy hashing another model. Revoke inference before queuing deletion.
    enum class Removal { REMOVING, FAILED }
    private val removals = AtomicReference<Map<String, Removal>>(emptyMap())
    private val stagingJobs = ConcurrentHashMap<String, Any>()
    val removalStates: Map<String, Removal> get() = removals.get()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val management = BoundedExecutors.singleThread("zeroinput-model-storage", 4, idleTimeoutMillis = 15_000)
    private val transfer = AtomicReference<LocalModelTransfer>()
    private val download by lazy { LocalModelDownloadTransport() }
    val worker = LocalModelExecutor()

    fun installedChatModels(): List<LocalModelEntry> = catalog.values.filter { it.chat != null && isInstalled(it.release.id) }

    fun status(id: String): LocalModelStore.Status? = installations.get()[id]

    fun installedRelease(id: String): LocalModelRelease? = status(id)?.release

    fun isInstalled(id: String): Boolean =
        removalStates[id] != Removal.REMOVING && status(id)?.let { it.release != null && !it.failedCheck } == true

    fun isSpeechInstalled(selection: String): Boolean =
        LocalModelCatalog.speechModel(selection)?.release?.id?.let(::isInstalled) == true

    fun refresh() {
        try { management.execute(::reload) } catch (_: RejectedExecutionException) { /* Refresh on the next foreground request. */ }
    }

    /** Ordinary refresh reads pointers and file metadata. Only an explicit settings check hashes all models. */
    fun verifyInstalled(ids: List<String> = catalog.keys.toList(), completed: () -> Unit): AutoCloseable? {
        val cancelled = AtomicBoolean()
        try {
            management.execute {
                try {
                    for (id in ids) {
                        if (cancelled.get()) break
                        store.acquire(id, cancelled::get)?.close()
                    }
                } catch (_: CancellationException) {
                    return@execute
                } finally {
                    reload()
                }
                if (!cancelled.get()) completed()
            }
        } catch (_: RejectedExecutionException) { return null }
        return AutoCloseable { cancelled.set(true) }
    }

    private val speechPreparation = AtomicReference<String?>()

    /** At most one check per selected model. No microphone, native session or editor references. */
    fun prepareSpeech(selection: String) {
        val id = SpeechModels.installation(selection)
        if (speechPreparation.get() == id || !isInstalled(id) || LocalModelCatalog.speechModel(id) == null) return
        if (speechPreparation.getAndSet(id) == id) return
        try {
            management.execute {
                try {
                    store.acquireForRecording(id) { speechPreparation.get() != id || !isInstalled(id) }?.close()
                } catch (_: CancellationException) {
                    return@execute
                } finally {
                    // A full storage queue can leave revoked downloads for any queued job to collect.
                    reload()
                }
            }
        } catch (_: RejectedExecutionException) {
            speechPreparation.compareAndSet(id, null)
        }
    }

    fun acquireForRecording(task: LocalModelExecutor.Task): LocalModelStore.Lease? {
        val id = task.modelId
        if (!isInstalled(id)) return null
        val lease = store.acquireForRecording(id) { task.cancelled || !isInstalled(id) }
        if (lease == null) refresh()
        return lease
    }

    fun acquireForInference(id: String, task: LocalModelExecutor.Task): LocalModelStore.Lease? {
        // A request may have passed its initial eligibility check before remove() cancelled the worker.
        if (removalStates[id] == Removal.REMOVING) return null
        val lease = store.acquire(id) { task.cancelled || removalStates[id] == Removal.REMOVING }
        if (lease == null) refresh()
        return lease
    }

    fun remove(id: String, completed: (Boolean) -> Unit) {
        require(id in catalog)
        val previous = removals.getAndUpdate { it + (id to Removal.REMOVING) }
        if (previous[id] == Removal.REMOVING) return completed(false)
        speechPreparation.compareAndSet(id, null)
        worker.cancel(id)
        listeners.forEach { it() }
        fun finish(removed: Boolean) {
            removals.updateAndGet { if (removed) it - id else it + (id to Removal.FAILED) }
            listeners.forEach { it() }
            completed(removed)
        }
        try {
            management.execute {
                val removed = try {
                    store.remove(id) != LocalModelStore.Cleanup.FAILED
                } catch (_: IOException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
                try { reload() } finally { finish(removed) }
            }
        } catch (_: RejectedExecutionException) { finish(false) }
    }

    fun observe(listener: () -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    private fun reload() {
        store.discardRevoked()
        val next = catalog.keys.associateWith(store::status)
        if (installations.getAndSet(next) != next) listeners.forEach { it() }
    }

    fun discard(retries: Collection<LocalModelStore.Retry>) {
        if (retries.isEmpty()) return
        retries.forEach { it.revoke() }
        // Revocation is immediate. Any queued reload can also collect these files if the queue is full.
        scheduleStagingCleanup(retries.map { it.release.id }.toSet())
    }

    fun stagingCleanupRunning(id: String) = stagingJobs.containsKey(id)

    fun retryStagingCleanup(id: String) {
        if (status(id)?.stagingCleanupFailed != true || stagingCleanupRunning(id)) return
        scheduleStagingCleanup(setOf(id)) { store.retryStagingCleanup(id) }
    }

    private fun scheduleStagingCleanup(ids: Set<String>, retry: () -> Unit = {}) {
        // Another page can revoke a newer download before the first cleanup finishes.
        val ticket = Any()
        ids.forEach { stagingJobs[it] = ticket }
        listeners.forEach { it() }
        fun finish() {
            ids.forEach { stagingJobs.remove(it, ticket) }
            listeners.forEach { it() }
        }
        try {
            management.execute {
                try {
                    retry()
                    reload()
                } finally { finish() }
            }
        } catch (_: RejectedExecutionException) { finish() }
    }

    fun install(retry: LocalModelStore.Retry, route: GitHubRoute = GitHubRoute.DIRECT,
        progress: (Long) -> Unit, completed: (InstallResult) -> Unit): LocalModelTransfer? {
        val entry = catalog[retry.release.id]?.takeIf { it.openForDownloads && it.release == retry.release } ?: return null
        if (retry.revoked || removalStates[entry.release.id] == Removal.REMOVING) return null
        val source = entry.source ?: return null
        if (source.directOnly && route != GitHubRoute.DIRECT) return null
        val task = LocalModelTransfer()
        if (!transfer.compareAndSet(null, task)) return null
        return try {
            management.execute {
                val result = install(entry, source, task, retry, route, progress)
                transfer.compareAndSet(task, null)
                if (result == InstallResult.INSTALLED) removals.updateAndGet {
                    if (it[entry.release.id] == Removal.FAILED) it - entry.release.id else it
                }
                reload()
                completed(result)
            }
            task
        } catch (_: RejectedExecutionException) {
            transfer.compareAndSet(task, null)
            null
        }
    }

    private fun install(entry: LocalModelEntry, source: LocalModelSource, task: LocalModelTransfer,
        retry: LocalModelStore.Retry, route: GitHubRoute, progress: (Long) -> Unit): InstallResult = try {
        store.download(retry, task, open = { file, offset -> download.open(source, file, task, offset, route) },
            validate = { files ->
                fun checkActive() {
                    task.checkActive()
                    if (retry.revoked) throw CancellationException()
                }
                try {
                    when (entry.chat) {
                        LocalChatTemplate.QWEN3 -> GgufMetadata.verify(files, "qwen3", ::checkActive)
                        LocalChatTemplate.PHI_4_MINI -> GgufMetadata.verify(files, "phi3", ::checkActive)
                        null -> Unit // Each speech graph, weight file and token table has an exact hash.
                    }
                } catch (_: IllegalArgumentException) {
                    throw DamagedLocalModel()
                }
            }, progress = progress)
        InstallResult.INSTALLED
    } catch (error: Exception) {
        when {
            task.hasTimedOut() -> InstallResult.TIMED_OUT
            task.isStopped() || error is CancellationException -> InstallResult.CANCELLED
            error is ModelSourceTimeout -> InstallResult.TIMED_OUT
            error is ModelSpaceUnavailable -> InstallResult.NO_SPACE
            error is ModelSourceUnavailable -> InstallResult.SOURCE_UNAVAILABLE
            error is UnverifiedModelResponse || error is DamagedLocalModel -> InstallResult.VERIFICATION_FAILED
            else -> InstallResult.FAILED
        }
    }

    enum class InstallResult { INSTALLED, CANCELLED, NO_SPACE, TIMED_OUT, SOURCE_UNAVAILABLE, VERIFICATION_FAILED, FAILED }

    override fun generate(request: LocalTextRequest, listener: (AiStreamEvent) -> Unit): AiRequestHandle {
        val entry = catalog[request.modelId]?.takeIf { isInstalled(request.modelId) }
        val style = entry?.chat ?: throw AiProviderError.Configuration("Local AI model is unavailable")
        fun deliver(task: LocalModelExecutor.Task, event: AiStreamEvent) {
            listener(when (task.stopReason) {
                LocalModelExecutor.Task.Stop.LOW_MEMORY -> AiStreamEvent.Failed(AiProviderError.LowMemory())
                LocalModelExecutor.Task.Stop.TIMEOUT -> AiStreamEvent.Failed(AiProviderError.LocalTimeout())
                LocalModelExecutor.Task.Stop.CANCELLED -> AiStreamEvent.Cancelled
                null -> event
            })
        }
        return worker.submitText(request.modelId, 120_000, ::deliver) { task ->
            try {
                checkActive(task)
                if (!hasRuntimeMemory()) throw AiProviderError.LowMemory()
                val lease = acquireForInference(request.modelId, task)
                    ?: throw AiProviderError.Configuration("Local AI model is unavailable")
                lease.use {
                    checkActive(task)
                    if (!hasRuntimeMemory()) throw AiProviderError.LowMemory()
                    val text = watchRuntimeMemory(task).use {
                        LlamaTextRuntime().generate(lease.files.first(), style, request, task) {
                            listener(AiStreamEvent.LocalGenerating)
                        }
                    }
                    checkActive(task)
                    if (text == null) AiStreamEvent.Failed(AiProviderError.Response("Local inference failed"))
                    else AiStreamEvent.Completed(text)
                }
            } catch (_: CancellationException) {
                AiStreamEvent.Cancelled
            } catch (error: AiProviderError) {
                AiStreamEvent.Failed(error)
            } catch (_: Exception) {
                AiStreamEvent.Failed(AiProviderError.Response("Local inference failed"))
            } catch (_: LinkageError) {
                AiStreamEvent.Failed(AiProviderError.Configuration("Local AI runtime is unavailable"))
            }
        } ?: throw AiProviderError.Policy("Another local model task is running")
    }

    fun cancelActive() = worker.cancelActive()

    // Called by explicit inference tasks on the worker, never by the keyboard event path.
    fun hasRuntimeMemory(): Boolean = !isLowMemory()

    fun watchRuntimeMemory(task: LocalModelExecutor.Task): AutoCloseable {
        val poll = worker.watchMemory(task, isLowMemory)
        // Bind the callback to this task. A delayed notification must never look up a new reader.
        val signals = RuntimeMemorySignals(task)
        try {
            application.registerComponentCallbacks(signals)
        } catch (failure: RuntimeException) {
            poll.close()
            throw failure
        }
        return AutoCloseable {
            poll.close()
            application.unregisterComponentCallbacks(signals)
        }
    }

    fun cancelChat() = worker.cancelChat()

    override fun close() {
        transfer.get()?.cancel()
        worker.close()
        management.shutdownNow()
        listeners.clear()
    }

    private fun checkActive(task: LocalModelExecutor.Task) {
        if (task.cancelled) throw CancellationException()
    }
}

// Some devices deliver no trim callbacks. Periodic checks remain active on every API level.
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
private class RuntimeMemorySignals(private val task: LocalModelExecutor.Task) : ComponentCallbacks2 {
    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    override fun onTrimMemory(level: Int) {
        // UI_HIDDEN and background levels have larger numbers but do not imply critical pressure.
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) task.checkMemory { true }
    }

    override fun onLowMemory() = task.checkMemory { true }
}

private fun systemLowMemory(context: Context): Boolean {
    val manager = context.getSystemService(ActivityManager::class.java) ?: return true
    return try {
        ActivityManager.MemoryInfo().also(manager::getMemoryInfo).lowMemory
    } catch (_: RuntimeException) {
        true
    }
}
