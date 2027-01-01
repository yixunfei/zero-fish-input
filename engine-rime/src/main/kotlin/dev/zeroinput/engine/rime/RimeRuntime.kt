package dev.zeroinput.engine.rime

import android.content.Context
import android.os.SystemClock
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.ChineseKeyboardLayout
import dev.zeroinput.engine.api.DoublePinyinScheme
import dev.zeroinput.engine.api.EditorContext
import dev.zeroinput.engine.api.InputEngine
import dev.zeroinput.engine.api.PublicResourceLease
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class RimeRuntime(context: Context,
    private val dictionaries: dev.zeroinput.engine.api.PublicDictionarySource = dev.zeroinput.engine.api.PublicDictionarySource.Empty,
    private val resources: dev.zeroinput.engine.api.PublicResourceSource? = null,
) : AutoCloseable {
    private val applicationContext = context.applicationContext
    private val lock = Any()
    private val activeEngines = AtomicInteger(0)
    private var configurationInstaller: RimeConfigurationInstaller? = null
    private var preparedSchemaId: String? = null
    private var initializationGeneration = 0L
    private val dictionaryRevision = java.util.concurrent.atomic.AtomicLong()
    private var preparedDictionaryRevision = -1L
    private var fallbackDictionaryRevision = -1L
    private var retryDictionariesAt = 0L
    private var workingDirectories: RimeAssetInstaller.Directories? = null
    private var resourceLease: PublicResourceLease? = null

    /** A publication signal only; native work waits until no editor owns an engine. */
    fun dictionariesChanged() { dictionaryRevision.incrementAndGet() }

    /** Call on the same serialized engine worker as initialization and native preparation. */
    fun prepareDictionariesIfIdle() {
        val requestedRevision = dictionaryRevision.get()
        val shouldCheck = synchronized(lock) {
            preparedDictionaryRevision != requestedRevision && activeEngines.get() == 0 &&
                initializationInFlightGeneration == null &&
                (fallbackDictionaryRevision != requestedRevision || SystemClock.elapsedRealtime() >= retryDictionariesAt)
        }
        if (!shouldCheck) return
        if (!isReady) {
            initialize()
            return
        }

        // Publications are revision signals, not proof that the native asset
        // identity changed. Resolve the generation first while the runtime is
        // idle, so a no-op publication does not retire a ready native runtime.
        val grammar = acquireOptionalGrammar()
        val unchanged = recoverable {
            grammar.getOrNull().use { assetInstaller(it).install() == workingDirectories }
        }.getOrDefault(false)
        synchronized(lock) {
            if (activeEngines.get() != 0 || initializationInFlightGeneration != null) return
            if (unchanged && isReady && dictionaryRevision.get() == requestedRevision) {
                recordPreparationLocked(requestedRevision, usingFallback = grammar.isFailure)
                return
            }
            close()
        }
        initialize()
    }

    private fun recordPreparationLocked(revision: Long, usingFallback: Boolean) {
        if (usingFallback) {
            preparedDictionaryRevision = -1L
            fallbackDictionaryRevision = revision
            retryDictionariesAt = SystemClock.elapsedRealtime() + DICTIONARY_RETRY_DELAY_MS
        } else {
            preparedDictionaryRevision = revision
            fallbackDictionaryRevision = -1L
        }
    }

    // A successful null means disabled or absent. Read failures leave this revision pending even if core works.
    private fun acquireOptionalGrammar() =
        recoverable { resources?.acquire("wanxiang-lts") }

    private fun assetInstaller(lease: PublicResourceLease?) = RimeAssetInstaller(
        applicationContext, dictionaries,
        resources != null || !applicationContext.assets.list("rime").orEmpty().contains(RIME_GRAMMAR_FILE),
        lease?.files?.get(RIME_GRAMMAR_ASSET),
    )

    /** Keeps a cancelled worker as the sole owner until its native work returns. */
    private var initializationInFlightGeneration: Long? = null
    private var finalizeWhenIdle = false
    @Volatile private var nativeInitialized = false
    private var nativeInitializationGeneration: Long? = null
    private val publicSyllables by lazy {
        applicationContext.assets.open("pinyin-syllables.txt").bufferedReader().use {
            it.readLines()
        }
    }
    private val nineKeyReadings by lazy { NineKeyReadings(publicSyllables) }
    private val relatedReadings by lazy { RelatedReadings(publicSyllables) }

    @Volatile
    var isReady: Boolean = false
        private set

    @Volatile
    var initializationError: Throwable? = null
        private set

    @Volatile
    var state: RimeRuntimeState = RimeRuntimeState.NOT_INITIALIZED
        private set

    @Volatile
    private var runtimeVersion: String = "unavailable"

    private val stateListeners = CopyOnWriteArrayList<(RimeRuntimeState) -> Unit>()

    fun addStateListener(listener: (RimeRuntimeState) -> Unit): AutoCloseable {
        stateListeners += listener
        recoverable { listener(state) }
        return object : AutoCloseable {
            override fun close() {
                stateListeners -= listener
            }
        }
    }

    fun initialize(): Boolean {
        val requestedDictionaryRevision = dictionaryRevision.get()
        val generation = synchronized(lock) {
            if (isReady) return true
            if (activeEngines.get() != 0 || initializationInFlightGeneration != null || nativeInitialized) return false
            initializationGeneration += 1
            initializationInFlightGeneration = initializationGeneration
            initializationError = null
            try { setState(RimeRuntimeState.INITIALIZING) }
            catch (failure: Throwable) {
                finishInitializationLocked(initializationGeneration)
                throw failure
            }
            initializationGeneration
        }
        if (!BuildConfig.HAS_NATIVE_RIME) {
            return failInitialization(generation, IllegalStateException("Native Rime is unavailable in this build"))
        }
        if (!NativeRimeBridge.isLoaded) {
            return failInitialization(
                generation,
                NativeRimeBridge.loadFailure() ?: IllegalStateException("Native Rime library could not be loaded"),
            )
        }

        return try {
            // Asset deployment and native verification may perform substantial I/O.
            // Keep them outside the runtime monitor so input callbacks can fail fast.
            val grammar = acquireOptionalGrammar()
            val candidateLease = grammar.getOrNull()
            val assets = try {
                assetInstaller(candidateLease)
            } catch (error: Throwable) {
                candidateLease?.close()
                throw error
            }
            val previous = workingDirectories
            var usingFallback = grammar.isFailure
            val directories = try {
                verifyDirectories(generation, candidateLease, assets::install)
            } catch (error: Exception) {
                if (error is java.util.concurrent.CancellationException) throw error
                if (error is InterruptedException) { Thread.currentThread().interrupt(); throw error }
                // Installation verifies the requested generation before native reuse.
                // Verify the persisted fallback only if that attempt failed.
                val last = previous ?: assets.lastVerified() ?: throw error
                val (fallback, lease) = assets.fallback(last) { acquireOptionalGrammar().getOrNull() }
                usingFallback = true
                verifyDirectories(generation, lease) { fallback }
            }
            val installer = RimeConfigurationInstaller(directories, publicSyllables)
            // A schema can create a session even when its translator has no
            // usable dictionary. Validate conversion before publishing readiness.
            val version = NativeRimeBridge.nativeVersion().ifBlank { "unavailable" }
            synchronized(lock) {
                if (generation != initializationGeneration || state != RimeRuntimeState.INITIALIZING) {
                    finalizeNativeLocked()
                    finishInitializationLocked(generation)
                    return false
                }
                configurationInstaller = installer
                workingDirectories = directories
                recordPreparationLocked(requestedDictionaryRevision, usingFallback)
                runtimeVersion = version
                initializationError = null
                preparedSchemaId = "zeroinput_pinyin"
                isReady = true
                finalizeWhenIdle = false
                setState(RimeRuntimeState.READY)
                finishInitializationLocked(generation)
            }
            // Cleanup is best effort and must not turn a verified runtime into a failure.
            recoverable { assets.markVerified(directories); assets.removeUnused(setOf(directories)) }
            true
        } catch (error: Throwable) {
            val result = failInitialization(generation, error)
            if (error is java.util.concurrent.CancellationException) throw error
            if (error is InterruptedException) { Thread.currentThread().interrupt(); throw error }
            if (error is Error && error !is LinkageError) throw error
            result
        }
    }

    private inline fun verifyDirectories(
        generation: Long,
        lease: PublicResourceLease?,
        resolve: () -> RimeAssetInstaller.Directories,
    ): RimeAssetInstaller.Directories {
        try {
            val directories = resolve()
            check(NativeRimeBridge.nativeInitialize(directories.shared.absolutePath, directories.user.absolutePath)) {
                "Native Rime initialization returned false"
            }
            synchronized(lock) {
                nativeInitialized = true
                nativeInitializationGeneration = generation
            }
            RimeInputEngine().use { RimeSessionVerifier.verify(it) }
            resourceLease = lease
            return directories
        } catch (error: Throwable) {
            // Even a failed conversion probe can leave a native reader open.
            try { synchronized(lock) { finalizeNativeLocked() } } finally { lease?.close() }
            throw error
        }
    }

    private fun failInitialization(generation: Long, error: Throwable): Boolean = synchronized(lock) {
        if (generation != initializationGeneration) {
            if (nativeInitializationGeneration == generation) finalizeNativeLocked()
            finishInitializationLocked(generation)
            return false
        }
        finalizeNativeLocked()
        isReady = false
        initializationError = error
        setState(RimeRuntimeState.FAILED)
        finishInitializationLocked(generation)
        false
    }

    private fun finishInitializationLocked(generation: Long) {
        if (initializationInFlightGeneration == generation) initializationInFlightGeneration = null
    }

    fun version(): String = if (isReady) runtimeVersion else "unavailable"

    internal fun createEngine(options: ChineseInputOptions, executor: java.util.concurrent.ExecutorService): InputEngine? = synchronized(lock) {
        check(isReady) { "Rime runtime is not initialized" }
        val id = PinyinAlgebra.schemaId(options)
        if (id != preparedSchemaId) {
            // Deploying a prism may perform substantial I/O under librime's lock.
            // The service first retires the idle native engine to a memory fallback.
            if (activeEngines.get() != 0) return null
            setState(RimeRuntimeState.INITIALIZING)
            try {
                val installer = checkNotNull(configurationInstaller)
                if (id != "zeroinput_pinyin") {
                    val (_, file) = installer.prepare(options)
                    check(NativeRimeBridge.nativeDeploySchema(file.absolutePath)) { "Input configuration deployment failed" }
                }
                installer.removeUnused(setOf(id))
                preparedSchemaId = id
            } catch (error: Exception) {
                if (error is java.util.concurrent.CancellationException) throw error
                if (error is InterruptedException) { Thread.currentThread().interrupt(); throw error }
                markFailed(error)
                return null
            }
        }
        try {
            val primary = createVerifiedPrimary(id, options)
            try {
                val engine = if (options.keyboardLayout == ChineseKeyboardLayout.NINE_KEY ||
                    options.effectiveDoublePinyinScheme != DoublePinyinScheme.OFF) primary else {
                    // Secondary sessions remain lazy and use the same serial worker.
                    ExpandingRimeEngine(primary, relatedReadings, { context ->
                        createSecondaryEngine(id, options, context)
                    }, executor, ::markFailedIfReady)
                }
                if (state != RimeRuntimeState.READY) setState(RimeRuntimeState.READY)
                engine
            } catch (error: Throwable) {
                primary.close()
                throw error
            }
        } catch (error: Exception) {
            if (error is java.util.concurrent.CancellationException) throw error
            if (error is InterruptedException) { Thread.currentThread().interrupt(); throw error }
            markFailed(error)
            null
        }
    }

    private fun createVerifiedPrimary(id: String, options: ChineseInputOptions): RimeInputEngine {
        val engine = RimeInputEngine(id, options, ::markFailed, ::releaseEngine,
            if (options.keyboardLayout == ChineseKeyboardLayout.NINE_KEY) nineKeyReadings else null)
            .also { synchronized(lock) { activeEngines.incrementAndGet() } }
        try {
            RimeSessionVerifier.verify(engine, options.keyboardLayout, options.effectiveDoublePinyinScheme)
            return engine
        } catch (error: Throwable) {
            engine.close()
            throw error
        }
    }

    private fun releaseEngine() = synchronized(lock) {
        if (activeEngines.get() <= 0) return@synchronized
        if (activeEngines.decrementAndGet() != 0) return@synchronized
        if (finalizeWhenIdle) {
            finalizeNativeLocked()
            finalizeWhenIdle = false
        }
        if (isReady && state == RimeRuntimeState.READY) {
            // A superseded prepared session can briefly delay a new configuration.
            // Its release makes that preparation retryable without polling or waits.
            setState(RimeRuntimeState.READY)
        }
    }

    private fun createSecondaryEngine(
        schemaId: String,
        options: ChineseInputOptions,
        context: EditorContext,
    ): RimeInputEngine = synchronized(lock) {
        check(isReady) { "Rime runtime is not initialized" }
        val engine = RimeInputEngine(schemaId, options, ::markFailed, ::releaseEngine)
            .also { activeEngines.incrementAndGet() }
        try {
            engine.start(context)
            engine
        } catch (error: Throwable) {
            engine.close()
            throw error
        }
    }

    private fun markFailedIfReady(error: Throwable) = synchronized(lock) {
        if (isReady) markFailed(error)
    }

    override fun close() = synchronized(lock) {
        initializationGeneration += 1
        if (initializationInFlightGeneration == null && activeEngines.get() == 0 && state != RimeRuntimeState.INITIALIZING) {
            finalizeNativeLocked()
            finalizeWhenIdle = false
        } else {
            // The worker owns native initialization until it reaches its final
            // generation check; a later initialize must wait for that check.
            finalizeWhenIdle = true
        }
        isReady = false
        preparedSchemaId = null
        preparedDictionaryRevision = -1L
        configurationInstaller = null
        runtimeVersion = "unavailable"
        initializationError = null
        setState(RimeRuntimeState.NOT_INITIALIZED)
    }

    /** Marks a runtime failure discovered while creating or using an engine. */
    internal fun markFailed(error: Throwable) = synchronized(lock) {
        if (!isReady) return
        isReady = false
        runtimeVersion = "unavailable"
        initializationError = error
        if (activeEngines.get() == 0) {
            finalizeNativeLocked()
        } else {
            // Existing sessions must destroy themselves before the global runtime
            // is finalized; otherwise close() would use freed native state.
            finalizeWhenIdle = true
        }
        setState(RimeRuntimeState.FAILED)
    }

    private fun finalizeNativeLocked() {
        try {
            if (nativeInitialized) {
                nativeInitialized = false
                nativeInitializationGeneration = null
                recoverable { NativeRimeBridge.nativeFinalize() }
            }
        } finally {
            resourceLease?.close()
            resourceLease = null
        }
    }

    private fun setState(value: RimeRuntimeState) {
        state = value
        stateListeners.forEach { listener ->
            recoverable { listener(value) }
        }
    }

    private companion object {
        const val DICTIONARY_RETRY_DELAY_MS = 10_000L
    }
}

enum class RimeRuntimeState {
    NOT_INITIALIZED,
    INITIALIZING,
    READY,
    FAILED,
}
