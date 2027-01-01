package dev.zeroinput.ime

import dev.zeroinput.engine.api.ChineseInputOptions

import android.content.Context
import dev.zeroinput.ime.clipboardguard.ClipboardGuardPreferences
import dev.zeroinput.ime.clipboardguard.ClipboardGuardRuntime
import dev.zeroinput.engine.api.InputEngine
import dev.zeroinput.engine.api.EngineDescriptor
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.NextWordPredictor
import dev.zeroinput.engine.dictionary.WordAssociationIndex
import dev.zeroinput.engine.english.EnglishEngineFactory
import dev.zeroinput.engine.rime.RimeEngineFactory
import dev.zeroinput.engine.rime.RimeRuntimeState
import dev.zeroinput.ime.personalization.QueuedPersonalizationStore
import dev.zeroinput.ime.settings.SettingsRepository
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.languagepack.LanguagePackInstaller
import dev.zeroinput.languagepack.LanguagePackRegistry
import dev.zeroinput.languagepack.InstalledLanguagePack
import dev.zeroinput.userdata.EmojiHistoryRepository
import dev.zeroinput.userdata.SecureClipboardVault
import dev.zeroinput.userdata.UserLexiconRepository
import dev.zeroinput.userdata.AiConfiguration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import dev.zeroinput.ime.ai.AiCoordinator
import dev.zeroinput.ime.ai.AiDataGeneration
import dev.zeroinput.ime.ai.OpenAiCompatibleProvider
import dev.zeroinput.ai.api.DeviceAgentPolicy
import dev.zeroinput.ai.api.DeviceApprovalMode
import dev.zeroinput.ai.api.DeviceCapabilityScope
import dev.zeroinput.ime.ai.device.DeviceAgentAccessibilityBroker
import dev.zeroinput.ime.ai.device.DeviceAgentCoordinator
import dev.zeroinput.ime.ai.device.DeviceModelMedia
import dev.zeroinput.ime.ai.device.DeviceCapabilityOverview
import dev.zeroinput.ime.ai.device.DeviceStage6Controller
import dev.zeroinput.ime.ai.device.AndroidDeviceStage6Platform

class AppGraph(context: Context) : AutoCloseable {
    private val applicationContext = context.applicationContext
    /**
     * Shared engine worker.  Rime initialization, language-pack discovery and
     * prepared engine creation are serialized to avoid competing for storage
     * and to keep librime's process-wide runtime transitions ordered.  The
     * queue is deliberately bounded because session changes can arrive in a
     * burst while this worker is still warming up.
     */
    internal val engineExecutor: ExecutorService = BoundedExecutors.singleThread(
        name = "zeroinput-engine-worker",
        queueCapacity = 2,
    )
    /**
     * The optional public association index must not delay creation of the
     * first native session.
     */
    private val engineMaintenanceExecutor: ExecutorService = BoundedExecutors.singleThread(
        name = "zeroinput-engine-maintenance",
        queueCapacity = 1,
    )
    internal val aiExecutor: ExecutorService = BoundedExecutors.singleThread(
        name = "zeroinput-ai-worker",
        queueCapacity = 1,
    )
    internal val aiProbeExecutor: ExecutorService = BoundedExecutors.singleThread(
        name = "zeroinput-ai-probe",
        queueCapacity = 1,
    )
    internal val aiCancellationExecutor: ExecutorService = BoundedExecutors.singleThread(
        name = "zeroinput-ai-cancel",
        queueCapacity = 2,
    )
    internal val aiDocumentExecutor: ExecutorService = BoundedExecutors.singleThread("zeroinput-ai-document", 1)
    internal val deviceAttachmentExecutor: ExecutorService = BoundedExecutors.singleThread("zeroinput-device-attachment", 1)
    internal val aiRemoteExecutor: ExecutorService = BoundedExecutors.singleThread("zeroinput-ai-remote", 2)
    private val pageReferenceExecutor = BoundedExecutors.singleThread("zeroinput-page-reference", 1)
    internal val aiPersistenceExecutor: ExecutorService = BoundedExecutors.singleThread(
        name = "zeroinput-ai-storage",
        queueCapacity = 2,
    )
    internal val deviceAgentExecutor: ExecutorService = BoundedExecutors.singleThread(
        name = "zeroinput-device-agent",
        queueCapacity = 4,
    )
    internal val deviceAgentScreenshotExecutor: ExecutorService = BoundedExecutors.singleThread(
        name = "zeroinput-device-agent-screenshot",
        queueCapacity = 1,
    )
    // Stage 6 providers may block in binder calls that do not accept cancellation.
    // Keep those reads off the broker/provider worker so one bad URI cannot stall
    // ordinary observation and action delivery.
    internal val deviceAgentStage6Executor: ExecutorService = BoundedExecutors.singleThread(
        name = "zeroinput-device-agent-stage6",
        queueCapacity = 2,
    )

    val settings = SettingsRepository(applicationContext)
    private val stegoHandoffDelegate = lazy {
        dev.zeroinput.ime.textstego.StegoHandoff(applicationContext, settings) { secureClipboard.captureGeneration() }
    }
    internal val stegoHandoff by stegoHandoffDelegate
    internal val keyboardBackgrounds = dev.zeroinput.ime.settings.KeyboardBackgroundStore(applicationContext, settings)
    internal val clipboardGuardPreferences = ClipboardGuardPreferences(applicationContext)
    internal val clipboardGuard = ClipboardGuardRuntime(applicationContext, clipboardGuardPreferences)
    private val personalPhraseReadings = dev.zeroinput.ime.personalization.PersonalPhraseReadings(applicationContext)
    val userLexicon = UserLexiconRepository(applicationContext, personalPhraseReadings::matches)
    val dictionaryEdits = dev.zeroinput.userdata.DictionaryEditRepository(applicationContext)
    val publicDictionaries = dev.zeroinput.languagepack.PublicDictionaryStore(applicationContext)
    val builtInDictionaries = dev.zeroinput.languagepack.BuiltInDictionaryStore(applicationContext, publicDictionaries)
    private val dictionaryPersonalization = dev.zeroinput.ime.personalization.DictionaryPersonalizationStore(
        userLexicon, dictionaryEdits, builtInDictionaries::activeIds, { settings.chineseInputOptions })
    private val queuedPersonalization = QueuedPersonalizationStore(
        delegate = dictionaryPersonalization,
        preload = { current ->
            userLexicon.warmUp(current)
            if (current()) dictionaryPersonalization.prepare()
        },
    )
    val personalization: dev.zeroinput.engine.api.PersonalizationStore = queuedPersonalization
    val emojiHistory = EmojiHistoryRepository(applicationContext)
    val expressions = dev.zeroinput.userdata.PersonalExpressionRepository(applicationContext)
    private val expressionListeners = CopyOnWriteArrayList<() -> Unit>()

    /** A manager that committed a change refreshes itself in its own foreground completion. */
    fun notifyExpressionsChanged(except: (() -> Unit)? = null) {
        expressionListeners.forEach { if (it !== except) runCatching(it) }
    }

    fun observeExpressions(listener: () -> Unit): AutoCloseable {
        expressionListeners += listener
        return AutoCloseable { expressionListeners -= listener }
    }
    val secureClipboard = SecureClipboardVault(applicationContext) {
        settings.privateDraftEnabled && settings.secureClipboardEnabled &&
            dev.zeroinput.ime.input.isPrivateDraftDeviceAvailable(applicationContext)
    }
    val aiConfiguration = dev.zeroinput.userdata.AiConfigurationRepository(applicationContext)
    val aiConversations = dev.zeroinput.userdata.AiConversationRepository(applicationContext)
    internal val localAiConversations = dev.zeroinput.userdata.AiConversationRepository.localModels(applicationContext)
    private val localModelsDelegate = lazy { dev.zeroinput.ime.localmodel.LocalModels(applicationContext) }
    internal val localModels by localModelsDelegate
    val aiContextLibrary = dev.zeroinput.userdata.AiContextLibraryRepository(applicationContext)
    val aiSkills = dev.zeroinput.userdata.AiSkillRepository(applicationContext)
    val aiConnections = dev.zeroinput.userdata.AiConnectionRepository(applicationContext)
    internal val aiConnectionGeneration = AiDataGeneration()
    private val aiConfigurationStorage = dev.zeroinput.ime.ai.AiConfigurationStorage(aiConfiguration, aiConversations,
        aiContextLibrary, aiSkills, aiConnections, localAiConversations)
    private val aiConfigurationState = dev.zeroinput.ime.ai.AiConfigurationState()
    private val aiLauncherEntry = dev.zeroinput.ime.ai.AiAssistantLauncherEntry(applicationContext)
    val aiCoordinator = AiCoordinator(OpenAiCompatibleProvider({ aiConfigurationSnapshot() ?: AiConfiguration() }, aiExecutor, aiCancellationExecutor,
        credentialReader = ::resolveAiCredentials))
    internal val standaloneAiCoordinator = AiCoordinator(OpenAiCompatibleProvider(
        { aiConfigurationSnapshot() ?: AiConfiguration() }, aiExecutor, aiCancellationExecutor,
        credentialReader = ::resolveAiCredentials,
    ))
    val aiDataGeneration = AiDataGeneration()
    internal val toolProvider: dev.zeroinput.ai.api.AiToolProvider = OpenAiCompatibleProvider(
        { aiConfigurationSnapshot() ?: AiConfiguration() }, aiExecutor, aiCancellationExecutor,
        credentialReader = ::resolveAiCredentials,
    )
    private val taskRuntimeDelegate = lazy { dev.zeroinput.ime.ai.AiTaskRuntime(applicationContext, ::aiConfigurationSnapshot,
        { settings.learningEnabled && !settings.incognitoMode }, aiDataGeneration, aiConnectionGeneration, toolProvider) }
    internal val aiTaskRuntime by taskRuntimeDelegate
    internal val aiContentInbox = dev.zeroinput.ime.ai.AiContentInbox()
    internal val pageReferences = dev.zeroinput.ime.ai.page.PageReferenceBroker(
        pageReferenceExecutor, { android.os.Handler(android.os.Looper.getMainLooper()).post(it) },
        enabled = { settings.aiPageReferencesEnabled && settings.learningEnabled && !settings.incognitoMode &&
            aiConfigurationSnapshot()?.let { it.enabled && it.networkAllowed } == true },
    )
    internal val deviceAgentBroker = DeviceAgentAccessibilityBroker(
        executor = deviceAgentExecutor,
        post = { android.os.Handler(android.os.Looper.getMainLooper()).post(it) },
        runtimeAllowed = { policy -> settings.learningEnabled && !settings.incognitoMode &&
            aiConfigurationSnapshot()?.let { it.enabled && it.networkAllowed } == true &&
            policy.isWithin(deviceAgentPolicySnapshot()) },
    )
    /** Direct stage 6 data access remains a separate approval and generation gate. */
    internal val deviceStage6Controller = DeviceStage6Controller(
        executor = deviceAgentStage6Executor,
        cancellationExecutor = aiCancellationExecutor,
        platform = AndroidDeviceStage6Platform(applicationContext),
        unlocked = {
            !applicationContext.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        },
        foregroundPackage = { deviceAgentBroker.currentWindow()?.packageName },
    )
    internal val deviceAgentCoordinator = DeviceAgentCoordinator(
        provider = OpenAiCompatibleProvider(
            { aiConfigurationSnapshot() ?: AiConfiguration() },
            deviceAgentExecutor,
            aiCancellationExecutor,
            credentialReader = ::resolveAiCredentials,
        ),
        broker = deviceAgentBroker,
        executor = deviceAgentExecutor,
        post = { android.os.Handler(android.os.Looper.getMainLooper()).post(it) },
        schedule = { delay, action ->
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            val callback = Runnable(action)
            handler.postDelayed(callback, delay)
            AutoCloseable { handler.removeCallbacks(callback) }
        },
        text = dev.zeroinput.ime.ai.device.DeviceAgentDescriptions(applicationContext),
        stage6Controller = deviceStage6Controller,
        modelMedia = { DeviceModelMedia.from(aiConfigurationSnapshot()?.activeProvider()) },
        sensorAvailable = { DeviceCapabilityOverview.sensorAvailable(applicationContext, it) },
    )
    private val aiImportSettingsObserver = settings.addChangeListener {
        if (taskRuntimeDelegate.isInitialized()) aiTaskRuntime.revoke()
        standaloneAiCoordinator.invalidate()
        aiDataGeneration.invalidate()
        aiContentInbox.clear()
        pageReferences.invalidate()
        deviceAgentCoordinator.stop()
        deviceAgentBroker.invalidate()
        deviceStage6Controller.invalidate()
    }

    fun deviceAgentPolicySnapshot(): DeviceAgentPolicy {
        val scope = settings.deviceAgentScope
        return DeviceAgentPolicy(
        enabled = settings.deviceAgentEnabled && scope != DeviceCapabilityScope.DISABLED,
        disclosureAccepted = settings.deviceAgentDisclosureAccepted,
        stage6DisclosureAccepted = settings.deviceAgentStage6DisclosureAccepted,
        stage6Capabilities = settings.deviceAgentStage6Capabilities,
        scope = scope,
        approvalMode = settings.deviceAgentApprovalMode,
        allowScreenshots = settings.deviceAgentAllowScreenshots,
        allowedPackages = settings.deviceAgentAllowedPackages,
        allowedCategories = settings.deviceAgentAllowedCategories,
        )
    }

    fun aiConfigurationSnapshot(): AiConfiguration? = aiConfigurationState.snapshot()

    /** Invoked only by a transport worker for an explicitly submitted operation. */
    internal fun resolveAiCredentials(expected: AiConfiguration): AiConfiguration {
        check(expected.enabled && expected.networkAllowed && aiConfigurationSnapshot() === expected)
        val loaded = aiConfiguration.read()
        check(aiConfigurationSnapshot() === expected && loaded.withoutCredentials() == expected)
        val selected = checkNotNull(loaded.activeProvider())
        return expected.copy(providers = expected.providers.map {
            if (it.id == selected.id) selected else it
        })
    }

    internal val settingsDeletions = dev.zeroinput.ime.settings.SettingsDeletionCoordinator(
        post = { android.os.Handler(android.os.Looper.getMainLooper()).post(it) },
        delete = { kind, completed ->
            when (kind) {
                dev.zeroinput.ime.settings.SettingsDeletion.PERSONALIZATION -> {
                    clearPersonalizationData()
                    completed(true)
                }
                dev.zeroinput.ime.settings.SettingsDeletion.SECURE_CLIPBOARD -> {
                    try {
                        secureClipboard.purge()
                    } finally {
                        securePaste.cancelRevoked()
                    }
                    completed(true)
                }
                dev.zeroinput.ime.settings.SettingsDeletion.AI -> clearAiData(completed)
            }
        },
    )

    private val aiConfigurationListeners = CopyOnWriteArrayList<() -> Unit>()
    private val aiAvailabilityListeners = CopyOnWriteArrayList<() -> Unit>()

    /** Refresh entry points after asynchronous publication without revoking a draft again. */
    fun observeAiAvailability(listener: () -> Unit): AutoCloseable {
        aiAvailabilityListeners += listener
        return AutoCloseable { aiAvailabilityListeners -= listener }
    }

    fun observeAiConfiguration(listener: () -> Unit): AutoCloseable {
        aiConfigurationListeners += listener
        return AutoCloseable { aiConfigurationListeners -= listener }
    }

    fun readAiConfiguration(forEditing: Boolean = false, completed: (Result<AiConfiguration>) -> Unit) {
        val token = aiConfigurationState.current()
        try {
            aiPersistenceExecutor.execute {
                val result = runCatching { aiConfigurationStorage.read() }
                val published = aiConfigurationState.publish(token, result.getOrNull())
                if (published) aiAvailabilityListeners.forEach { it() }
                val launcherUpdated = runCatching {
                    aiLauncherEntry.synchronize(aiConfigurationState.snapshot()?.enabled == true)
                }.isSuccess
                if (!launcherUpdated) {
                    completed(Result.failure(IllegalStateException("AI launcher unavailable")))
                } else if (published) {
                    completed(if (forEditing) result else result.map(AiConfiguration::withoutCredentials))
                } else if (forEditing) completed(result.mapCatching {
                    checkNotNull(aiConfigurationState.forEditing(token, it)) { "AI configuration revoked" }
                })
                else completed(Result.failure(IllegalStateException("AI configuration revoked")))
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            completed(Result.failure(IllegalStateException("AI settings unavailable")))
        }
    }

    /** Immediately revokes use of the old endpoint, then durably saves on the AI storage queue. */
    fun updateAiConfiguration(value: AiConfiguration, completed: (Boolean) -> Unit) {
        val token = revokeAiConfiguration()
        enqueueAiControl(completed) {
            check(aiConfigurationState.isCurrent(token))
            aiConfigurationStorage.write(value)
            check(aiConfigurationState.publish(token, value, explicitControl = true))
        }
    }

    fun clearAiData(completed: (Boolean) -> Unit) {
        val token = revokeAiConfiguration()
        settings.clearLocalModelChoices()
        enqueueAiControl(completed) {
            aiConfigurationStorage.clear()
            check(aiConfigurationState.publish(token, AiConfiguration(), explicitControl = true))
        }
    }

    private fun revokeAiConfiguration(): Long {
        if (taskRuntimeDelegate.isInitialized()) aiTaskRuntime.revoke()
        if (localModelsDelegate.isInitialized()) localModels.cancelActive()
        aiContentInbox.clear()
        pageReferences.invalidate()
        val token = aiConfigurationState.revoke()
        aiDataGeneration.invalidate()
        aiCoordinator.invalidate()
        standaloneAiCoordinator.invalidate()
        deviceAgentCoordinator.stop()
        deviceAgentBroker.invalidate()
        aiConfigurationListeners.forEach { it() }
        return token
    }

    private fun enqueueAiControl(completed: (Boolean) -> Unit, work: () -> Unit) {
        try {
            aiPersistenceExecutor.execute {
                val result = runCatching(work)
                if (result.isSuccess) aiAvailabilityListeners.forEach { it() }
                val launcherUpdated = runCatching {
                    aiLauncherEntry.synchronize(aiConfigurationState.snapshot()?.enabled == true)
                }.isSuccess
                completed(result.isSuccess && launcherUpdated)
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { completed(false) }
    }
    internal val securePaste = dev.zeroinput.ime.clipboard.SecurePasteCoordinator(applicationContext, settings, secureClipboard)
    val languagePacks = LanguagePackInstaller(applicationContext)
    val languagePackRegistry = LanguagePackRegistry(languagePacks)
    internal val languagePackExecutor = BoundedExecutors.singleThread("zeroinput-language-packs", 8)
    val publicResources = dev.zeroinput.languagepack.PublicResourceStore(applicationContext)
    val rime = RimeEngineFactory(applicationContext, engineExecutor, builtInDictionaries, publicResources)
        .also { factory ->
            publicDictionaries.onPublished = { factory.runtime.dictionariesChanged(); dictionaryDataChanged() }
            builtInDictionaries.onPublished = { factory.runtime.dictionariesChanged(); dictionaryDataChanged() }
            dictionaryEdits.onPublished = { dictionaryDataChanged() }
            dictionaryEdits.onInvalidated = { dictionaryDataChanged() }
            publicResources.onPublished = { factory.runtime.dictionariesChanged() }
        }
    private val rimeWarmupQueued = AtomicBoolean()
    private val associationWarmupQueued = AtomicBoolean()
    internal val associationWarmupRequested: Boolean get() = associationWarmupQueued.get()
    @Volatile private var associationPredictor = NextWordPredictor.Empty
    val nextWordPredictor = NextWordPredictor { language, context, limit ->
        associationPredictor.suggest(language, context, limit)
    }

    /** Called only when the visible editor may show next-word candidates. */
    internal fun requestAssociationWarmup() {
        if (associationWarmupQueued.compareAndSet(false, true)) {
            try {
                engineMaintenanceExecutor.execute {
                    associationPredictor = runCatching { WordAssociationIndex.loadBundled() }
                        .getOrDefault(NextWordPredictor.Empty)
                }
            } catch (_: RejectedExecutionException) {
                associationWarmupQueued.set(false)
            }
        }
        queuedPersonalization.warmFrequencyLookup()
    }

    // Personal suggestions are merged once by the controller, under the shared threshold policy.
    private val english = EnglishEngineFactory()
    @Volatile
    private var languagePackSnapshot: List<InstalledLanguagePack> = emptyList()
    @Volatile
    private var languagePackDiscoveryComplete = false
    private val languagePackRefreshLock = Any()
    private val languagePackListeners = CopyOnWriteArrayList<() -> Unit>()
    private val personalizationListeners = CopyOnWriteArrayList<() -> Unit>()
    private val dictionaryScriptObserver = rime.runtime.addStateListener {
        // Native OpenCC becomes available with the runtime. Discard worker results
        // prepared by the fallback before any newly prepared native engine uses them.
        queuedPersonalization.invalidatePreparedData()
    }

    init {
        // A stopped management page drops its UI callback even after a durable change.
        userLexicon.onManagementChange = queuedPersonalization::invalidatePendingWrites
        engineMaintenanceExecutor.execute(english::prepare)
        readAiConfiguration {}
    }

    internal fun requestNativeWarmup(request: EngineWarmupRequest) {
        if (!request.privacy.suggestionsAllowed || request.language != InputLanguage.CHINESE ||
            request.languagePackKey != null || rime.runtime.state != RimeRuntimeState.NOT_INITIALIZED ||
            !rimeWarmupQueued.compareAndSet(false, true)) return
        try {
            // Public runtime preparation belongs to the process. Switching
            // editors cancels the session ticket without interrupting deployment.
            engineExecutor.execute {
                try {
                    if (rime.runtime.state == RimeRuntimeState.NOT_INITIALIZED) runCatching { rime.warmUp() }
                } finally {
                    rimeWarmupQueued.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            rimeWarmupQueued.set(false)
        }
    }

    private fun dictionaryDataChanged() {
        queuedPersonalization.invalidatePreparedData()
        personalizationListeners.forEach { listener -> runCatching(listener) }
    }

    fun createEngine(language: InputLanguage): InputEngine = when (language) {
        InputLanguage.CHINESE -> rime.create()
        InputLanguage.ENGLISH -> english.create()
    }

    /**
     * Returns a predictable, in-memory engine for the first input frame.  It
     * must stay cheap: callers invoke it from the IME lifecycle thread while
     * the native/data-backed replacement is prepared in the worker below.
     */
    fun createImmediateEngine(language: InputLanguage): InputEngine = when (language) {
        InputLanguage.CHINESE -> rime.createFallback(settings.chineseInputOptions)
        InputLanguage.ENGLISH -> english.createImmediate()
    }

    /** Drafts share only public conversion options, never editor or personal data. */
    fun createDraftEngine(language: InputLanguage, options: ChineseInputOptions = ChineseInputOptions()): InputEngine = when (language) {
        InputLanguage.CHINESE -> rime.createFallback(options)
        InputLanguage.ENGLISH -> english.createImmediate()
    }

    /**
     * Creates the engine requested by a warm-up ticket.  A null result means
     * that the runtime or language-pack registry is not ready yet; the caller
     * keeps the immediate fallback and retries on the corresponding state
     * callback.
     */
    internal fun prepareEngine(request: EngineWarmupRequest): InputEngine? {
        if (!request.privacy.suggestionsAllowed) return null
        if (request.language == InputLanguage.CHINESE && request.languagePackKey == null) {
            rime.runtime.prepareDictionariesIfIdle()
        }
        if (request.retryInitialization && request.language == InputLanguage.CHINESE &&
            request.languagePackKey == null && !rime.runtime.isReady) rime.warmUp()
        val candidate = if (request.languagePackKey != null) {
            if (!isLanguagePackDiscoveryComplete()) refreshLanguagePacks(force = false)
            createLanguagePackEngine(request.languagePackKey)
        } else {
            when (request.language) {
                InputLanguage.CHINESE -> rime.createNativeOrNull(request.chineseOptions, engineExecutor)
                InputLanguage.ENGLISH -> english.create()
            }
        }
        if (candidate == null) return null
        val supportsLanguage = runCatching {
            request.language in candidate.descriptor.languages
        }.getOrDefault(false)
        if (!supportsLanguage) runCatching { candidate.close() }
        return candidate.takeIf { supportsLanguage }
    }

    fun createLanguagePackEngine(packKey: String): InputEngine? = languagePackRegistry.create(packKey)

    fun refreshLanguagePacks() { refreshLanguagePacks(force = true) }

    /** Finish a committed change even when the initiating settings page is destroyed. */
    internal fun changeLanguagePack(pack: InstalledLanguagePack, enabled: Boolean?): Boolean =
        refreshLanguagePacks(force = true, change = {
            if (enabled == null) languagePacks.remove(pack) else languagePacks.setEnabled(pack, enabled)
        })

    private fun refreshLanguagePacks(force: Boolean, change: (() -> Boolean)? = null): Boolean {
        var changed = true
        var refreshed = false
        val listeners = synchronized(languagePackRefreshLock) {
            if (!force && isLanguagePackDiscoveryComplete()) return true
            if (change != null) {
                changed = change()
                if (changed) {
                    languagePackDiscoveryComplete = false
                    languagePackSnapshot = languagePacks.installedSnapshot()
                    settings.reconcileLanguagePack(languagePackRegistry::supports)
                }
            }
            // Keep discovery failures isolated from the core engine.  The
            // previous verified registry remains usable when a filesystem scan
            // is interrupted, while listeners still receive a terminal
            // notification so the UI/IME can retry or fall back deterministically.
            runCatching { languagePackRegistry.refresh() }.onSuccess { installed ->
                languagePackSnapshot = installed
                // Replacing a pack can change its language without changing its ID or version.
                settings.reconcileLanguagePack(languagePackRegistry::supports)
                languagePackDiscoveryComplete = true
                refreshed = true
            }
            languagePackListeners.toList()
        }
        listeners.forEach { listener -> runCatching(listener) }
        check(changed)
        return refreshed
    }

    fun isLanguagePackDiscoveryComplete(): Boolean = languagePackDiscoveryComplete && !languagePackRegistry.refreshPending

    /** Returns the last verified package snapshot without touching disk. */
    fun installedLanguagePacks(): List<InstalledLanguagePack> = languagePackSnapshot

    fun addLanguagePackListener(listener: () -> Unit): AutoCloseable {
        languagePackListeners += listener
        runCatching(listener)
        return object : AutoCloseable {
            override fun close() {
                languagePackListeners -= listener
            }
        }
    }

    /** Clears user phrases, frequencies, and emoji recency through their queued stores. */
    fun clearPersonalizationData() {
        // Settings invokes this on its worker.  Wait for the encrypted phrase
        // deletion so a process death immediately after the confirmation
        // cannot resurrect the old dictionary on the next launch.
        var failure: Throwable? = null
        fun attempt(operation: () -> Unit) {
            try {
                operation()
            } catch (error: Throwable) {
                failure = failure?.also { it.addSuppressed(error) } ?: error
            }
        }
        attempt(queuedPersonalization::clearAndAwait)
        attempt(emojiHistory::clear)
        attempt(expressions::clear)
        notifyExpressionsChanged()
        personalizationListeners.forEach { listener -> runCatching(listener) }
        if (failure != null) throw failure
    }

    fun addPersonalizationListener(listener: () -> Unit): AutoCloseable {
        personalizationListeners += listener
        return object : AutoCloseable {
            override fun close() {
                personalizationListeners -= listener
            }
        }
    }

    fun registeredEngineDescriptors(): List<EngineDescriptor> =
        listOf(rime.descriptor, english.descriptor) + languagePackRegistry.descriptors()

    override fun close() {
        if (stegoHandoffDelegate.isInitialized()) stegoHandoff.destroy()
        settingsDeletions.close()
        pageReferences.invalidate()
        pageReferenceExecutor.shutdownNow()
        keyboardBackgrounds.close()
        securePaste.close()
        clipboardGuard.close()
        clipboardGuardPreferences.close()
        engineExecutor.shutdownNow()
        engineMaintenanceExecutor.shutdownNow()
        languagePackExecutor.shutdownNow()
        aiConfigurationListeners.clear()
        aiAvailabilityListeners.clear()
        aiCoordinator.close()
        standaloneAiCoordinator.close()
        if (localModelsDelegate.isInitialized()) localModels.close()
        deviceAgentCoordinator.close()
        deviceStage6Controller.close()
        deviceAgentBroker.close()
        aiContentInbox.clear()
        aiExecutor.shutdownNow()
        aiProbeExecutor.shutdownNow()
        aiDocumentExecutor.shutdownNow()
        deviceAttachmentExecutor.shutdownNow()
        aiRemoteExecutor.shutdownNow()
        if (taskRuntimeDelegate.isInitialized()) aiTaskRuntime.close()
        aiImportSettingsObserver.close()
        aiCancellationExecutor.shutdown()
        aiPersistenceExecutor.shutdownNow()
        deviceAgentExecutor.shutdownNow()
        deviceAgentScreenshotExecutor.shutdownNow()
        deviceAgentStage6Executor.shutdownNow()
        queuedPersonalization.close()
        dictionaryScriptObserver.close()
        languagePackSnapshot = emptyList()
        languagePackListeners.clear()
        personalizationListeners.clear()
        expressionListeners.clear()
        languagePackRegistry.close()
        rime.close()
    }
}
