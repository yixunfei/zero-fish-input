package dev.zeroinput.ime

import dev.zeroinput.ime.core.CommitTextResult
import android.content.Intent
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import android.widget.Toast
import androidx.core.view.WindowCompat
import androidx.core.view.doOnPreDraw
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.ChineseKeyboardLayout
import dev.zeroinput.engine.api.DoublePinyinScheme
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import dev.zeroinput.ime.core.privacy.EditorPrivacyPolicy
import dev.zeroinput.engine.rime.RimeRuntimeState
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.core.InputSessionController
import dev.zeroinput.ime.input.AndroidEditorConnection
import dev.zeroinput.ime.input.languageForSubtype
import dev.zeroinput.ime.settings.MainActivity
import dev.zeroinput.ime.settings.SecureClipboardManagerActivity
import dev.zeroinput.ime.clipboardguard.ClipboardGuardSettingsActivity
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.SecureClipboardItemUi
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.ime.ui.InputEngineStatus
import dev.zeroinput.ime.ui.EmojiCatalog
import dev.zeroinput.ime.ui.EmojiEntry
import dev.zeroinput.ime.ui.PersonalExpressionsUi
import dev.zeroinput.ime.expressions.presentation
import dev.zeroinput.ime.expressions.ExpressionManagerActivity
import dev.zeroinput.ime.expressions.KaomojiCandidateIndex
import dev.zeroinput.ime.handwriting.HandwritingCoordinator
import dev.zeroinput.ime.handwriting.HandwritingResult
import dev.zeroinput.ime.handwriting.OnnxHandwritingRecognizer
import dev.zeroinput.ime.dictionaries.DictionaryManagerActivity
import dev.zeroinput.ime.localmodel.DictationPermissionActivity
import dev.zeroinput.ime.localmodel.LocalImeDictation
import dev.zeroinput.ime.localmodel.LocalModelCatalog
import dev.zeroinput.languagepack.PublicResourceCatalog
import dev.zeroinput.model.OfflineHandwritingRecognizer
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong
import dev.zeroinput.ai.api.AiAction
import dev.zeroinput.ai.api.AiStreamEvent

class ZeroInputService : InputMethodService() {
    private var clipboardGuardObserver: AutoCloseable? = null
    private var expressionObserver: AutoCloseable? = null
    private var personalExpressionCache = PersonalExpressionsUi()
    private var personalExpressionRevision = -1L
    private val kaomojiCandidates by lazy {
        KaomojiCandidateIndex {
            if (personalExpressionRevision == graph.expressions.revision()) personalExpressionCache
            else PersonalExpressionsUi()
        }
    }
    private val graph: AppGraph
        get() = (application as ZeroInputApplication).graph

    private var inputView: ZeroInputView? = null
    private var inputViewActive = false
    private var hardwareEngineDemand = false
    private var pendingVisibleWarmup: Runnable? = null
    private var currentAppearance: dev.zeroinput.ime.ui.KeyboardAppearance? = null
    private val appearanceBinding by lazy { dev.zeroinput.ime.settings.KeyboardAppearanceBinding(graph.keyboardBackgrounds) }
    private var controller: InputSessionController? = null
    private var editorConnection: AndroidEditorConnection? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val selectionReader = dev.zeroinput.ime.clipboard.ClipboardSelectionReader({ mainHandler.post(it) })
    private val modelRanking = dev.zeroinput.ime.model.ModelRankingCoordinator(
        createScorer = { dev.zeroinput.model.RobertaMiniScorer(graph.publicResources) },
        post = { mainHandler.post(it) },
        currentController = { controller },
        allowed = { modelRankingAllowed() },
        resourceRevision = { graph.publicResources.revision },
    )
    private var handwritingCoordinator: HandwritingCoordinator? = null
    private var glideInput: dev.zeroinput.ime.glide.GlideInputBinding? = null
    private val keyboardWindow by lazy {
        dev.zeroinput.ime.keyboard.KeyboardWindowLayout(this, graph.settings) {
            modelRanking.invalidate()
            handwritingCoordinator?.invalidate()
            inputView?.clearHandwriting()
            registerInteraction()
            syncSessionPrivacy()
        }
    }
    private val reconversionExpiry = Runnable { controller?.invalidateReconversion() }
    private var reconversionExpiryScheduled = false
    private val secureClipboardExecutor = BoundedExecutors.singleThread(
        name = "zeroinput-secure-clipboard",
        queueCapacity = 1,
    )
    private val clipboardGuide = dev.zeroinput.ime.clipboard.ClipboardEnableGuide()
    private val clipboardCopy by lazy {
        dev.zeroinput.ime.clipboard.KeyboardClipboardCopy(
            mainHandler, secureClipboardExecutor, graph.secureClipboard, packageName,
            authenticate = { callback ->
                dev.zeroinput.ime.auth.AuthenticationBroker.requestCancellable(this, callback = callback)
            },
            render = {
                if (it == null) clipboardGuide.close()
                inputView?.renderCopyConfirmation(it)
            },
            onAuthenticated = ::bindCopyConfirmation,
            onAuthenticationFailed = { Toast.makeText(this, R.string.authentication_failed, Toast.LENGTH_SHORT).show() },
            onSaved = { success, enable ->
                if (enable) graph.settings.secureClipboardEnabled = true
                inputView?.let(::renderLocalPanels)
                Toast.makeText(this, if (success) R.string.clipboard_import_saved else R.string.operation_failed,
                    Toast.LENGTH_SHORT).show()
            },
        )
    }
    /**
     * Local encrypted indexes are intentionally kept off the IME main thread.
     * Keystore access can block on first use even when the payload is small.
     */
    private val localDataExecutor = BoundedExecutors.singleThread(
        name = "zeroinput-local-data",
        queueCapacity = 2,
    )
    private val clipboardIndex = dev.zeroinput.ime.clipboard.ClipboardIndexLoader(
        localDataExecutor, mainHandler,
        load = { current ->
            graph.secureClipboard.summaries { current() && graph.settings.secureClipboardEnabled }
                .mapIndexed { index, item ->
                    SecureClipboardItemUi(item.id, getString(R.string.secure_clipboard_ordinal, index + 1))
                }
        },
        render = { enabled, items, failed, loading -> inputView?.renderSecureClipboard(enabled, items, failed, loading) },
    )
    @Volatile
    private var recentEmojiCache: List<String> = emptyList()
    @Volatile
    private var localPanelRevision = 0L
    private var localPanelTask: Future<*>? = null
    @Volatile
    private var sessionSequence = 0L
    /** Monotonic UI interaction counter used to invalidate pending pastes. */
    private var interactionSequence = 0L
    private val sentenceCase = dev.zeroinput.ime.input.EditorSentenceCase()
    @Volatile
    private var activeSession: InputSession? = null
    private val shapeLookup by lazy {
        dev.zeroinput.ime.input.ShapeLookup(assets, mainHandler, ::commitShape)
    }
    private val privateDraft by lazy {
        dev.zeroinput.ime.input.PrivateDraftInput({ graph }, mainHandler, ::canUsePrivateDraft,
            ::privateDraftCommitTarget, onSaved = { inputView?.let(::renderLocalPanels) }) {
            Toast.makeText(this, it, Toast.LENGTH_SHORT).show()
        }
    }
    private var privateDraftDefault = false
    private var textStego: dev.zeroinput.ime.textstego.StegoWorkspace? = null
    private var privateDraftToggle: dev.zeroinput.ime.auth.AuthenticationBroker.RequestHandle? = null
    private var screenOffRegistered = false
    private val screenOff = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                cancelLocalDictation()
                editorConnection?.cancelCommitConfirmation()
                val privateOpen = inputView?.let { it.isPrivateDraftOpen || it.isTextStegoOpen } == true
                inputView?.closeAuxiliaryInput()
                privateDraftToggle?.close()
                clipboardCopy.cancel()
                clipboardIndex.clear()
                handwritingCoordinator?.invalidate()
                inputView?.clearHandwriting()
                cancelPasteConsent()
                cancelSecureClipboardRequest()
                if (privateOpen) requestHideSelf(0)
            }
        }
    }
    private var languagePackObserver: AutoCloseable? = null
    private var settingsObserver: AutoCloseable? = null
    private var localModelObserver: AutoCloseable? = null
    private val editorPrivacy = EditorPrivacyPolicy()
    private val dictationDelegate = lazy { LocalImeDictation(this, graph.localModels, mainHandler, ::renderDictation) }
    private val dictation by dictationDelegate
    private var aiThinkingObserver: AutoCloseable? = null
    private var personalizationObserver: AutoCloseable? = null
    private var personalCandidatesObserver: AutoCloseable? = null
    private var runtimeObserver: AutoCloseable? = null
    private var engineWarmupCoordinator: EngineWarmupCoordinator? = null
    private var engineWarmupDelivery: EngineWarmupResultDelivery? = null
    private var engineWarmupTicket: Long? = null
    private var engineWarmupContext: EngineWarmupRequest? = null
    private var installedEngineWarmupContext: EngineWarmupRequest? = null
    private var unavailableEngineWarmupContext: EngineWarmupRequest? = null
    private var engineWarmupInFlight = false
    private var engineWarmupRetry = false
    private var languagePackReloadPending = false
    private var sessionChineseOptions = ChineseInputOptions()
    private var nativeRetryRequested = false
    private val aiDraft = dev.zeroinput.ime.input.LocalDraftInput(
        graph = { graph }, post = { mainHandler.post(it) }, removePosted = mainHandler::removeCallbacks,
        render = { text, preedit, state -> inputView?.renderAiDraft(text, state, preedit, sessionChineseOptions) },
        maxChars = dev.zeroinput.ai.api.AiLimits.MAX_INPUT_CHARS, onLengthLimit = { showAiFeedback(R.string.private_draft_length_limit) },
        renderCaret = { inputView?.renderAiDraftCaret(it) },
    )
    /** Device tasks use a fresh draft and never inherit editor composition or AI context. */
    private val deviceAgentDraft = dev.zeroinput.ime.input.LocalDraftInput(
        graph = { graph }, post = { mainHandler.post(it) }, removePosted = mainHandler::removeCallbacks,
        render = { text, preedit, state -> inputView?.renderAiDeviceAgentDraft(text, state, preedit, sessionChineseOptions) },
        maxChars = dev.zeroinput.ai.api.DeviceAgentLimits.MAX_TASK_CHARS, onLengthLimit = { showAiFeedback(R.string.private_draft_length_limit) },
        renderCaret = { inputView?.renderAiDraftCaret(it) },
    )
    private var deviceAgentRequestHandle: dev.zeroinput.ai.api.AiRequestHandle? = null
    private val searchDraft = dev.zeroinput.ime.input.LocalDraftInput(
        graph = { graph }, post = { mainHandler.post(it) }, removePosted = mainHandler::removeCallbacks,
        // The emoji search matches live against everything typed, including the
        // unfinished pre-edit, so the query keeps the engine's formatted string.
        render = { text, _, state -> inputView?.renderSearchDraft(text + state.snapshot.composition, state) },
        maxChars = 64, multiline = false,
        renderCaret = { inputView?.renderSearchDraftCaret(it) },
    )
    private var aiObserver: AutoCloseable? = null
    private val aiAttachments = mutableListOf<dev.zeroinput.ai.api.AiAttachment>()
    private val aiWorkbench by lazy {
        dev.zeroinput.ime.ai.AiWorkbenchController(
            graph.aiCoordinator, graph.aiConversations, graph.aiPersistenceExecutor,
            graph::aiConfigurationSnapshot, graph.aiDataGeneration,
            post = { mainHandler.post(it) }, allowed = ::aiAllowed,
            generationPolicy = { config -> dev.zeroinput.ime.ai.AiEditorPolicy.generationPolicy(
                config.enabled, config.networkAllowed, activeSession?.controller?.state?.privacy,
            ) },
            render = { inputView?.renderAi(it) },
            renderList = { inputView?.renderAiConversations(it) },
            renderConversation = { inputView?.renderAiConversation(it) },
            renderModels = { models, selected -> inputView?.renderAiModels(models, selected) },
            renderContext = { inputView?.renderAiContext(it) },
            renderHistoryStatus = { saving, loading, failed -> inputView?.renderAiHistoryStatus(saving, loading, failed) },
            contextCurrent = { !aiPageBinding.isInitialized() || aiPages.referencesCurrent() },
            storageFailed = { showAiFeedback(dev.zeroinput.ime.ui.R.string.ai_storage_failed) },
            localModels = graph.localModels, localConversations = graph.localAiConversations,
            localEnabled = { graph.settings.localAiEnabled },
            preference = graph.settings.keyboardModel,
        )
    }

    private val aiNameEditor by lazy {
        dev.zeroinput.ime.ai.AiConversationNameEditor(
            draftText = aiDraft::submittedText, replaceDraft = aiDraft::replaceCommittedText,
            stopRequest = aiWorkbench::stop, renameConversation = aiWorkbench::renameConversation,
            render = { inputView?.renderAiRenaming(it) },
            rejected = { showAiFeedback(dev.zeroinput.ime.ui.R.string.ai_rename_invalid) },
        )
    }
    private val aiPageBinding: Lazy<dev.zeroinput.ime.ai.page.AiPageReferenceBinding> = lazy {
        dev.zeroinput.ime.ai.page.AiPageReferenceBinding(graph.pageReferences,
            mainHandler, aiWorkbench, ::aiAllowed,
            { currentInputEditorInfo?.packageName }, { inputView },
            { launchActivity(dev.zeroinput.ime.ai.page.PageReferenceSettingsActivity::class.java) },
            ::showAiContextRejected)
    }
    private val aiPages: dev.zeroinput.ime.ai.page.AiPageReferenceBinding by aiPageBinding

    private fun showAiContextRejected() = showAiFeedback(dev.zeroinput.ime.ui.R.string.ai_context_rejected)

    private fun showAiFeedback(message: Int) {
        android.widget.Toast.makeText(this, message,
            android.widget.Toast.LENGTH_LONG).show()
    }

    // Settings-derived values mirrored in memory so the per-keystroke engine
    // probe does not re-read SharedPreferences. Refreshed synchronously by the
    // settings observer before its posted main-thread turn; this preserves the
    // immediate privacy-tightening boundary for the next key dispatch.
    @Volatile private var configuredChineseOptions = ChineseInputOptions()
    @Volatile private var configuredPrivacy = PrivacyConfiguration()
    @Volatile private var configuredHapticFeedback = true
    @Volatile private var configuredSoundEffects = false
    @Volatile private var configuredWordAssociations = true
    @Volatile private var configuredPairedSymbols = true
    @Volatile private var configuredLanguage = InputLanguage.CHINESE
    @Volatile private var configuredLanguagePackKey: String? = null
    @Volatile private var configuredModelRanking = false

    private fun refreshConfiguredSettings() {
        configuredChineseOptions = graph.settings.chineseInputOptions
        configuredPrivacy = graph.settings.privacyConfiguration()
        configuredHapticFeedback = graph.settings.hapticFeedbackEnabled
        configuredSoundEffects = graph.settings.soundEffectsEnabled
        configuredWordAssociations = graph.settings.wordAssociationsEnabled
        configuredPairedSymbols = graph.settings.pairedSymbolsEnabled
        configuredLanguage = graph.settings.lastLanguage
        configuredLanguagePackKey = graph.settings.lastLanguagePackKey
        configuredModelRanking = graph.settings.experimentalModelRanking
    }
    @Volatile
    private var secureClipboardRequest: SecureClipboardRequest? = null
    private var pasteConsentObserver: AutoCloseable? = null
    /**
     * Invalidates asynchronous writes when the active privacy/session
     * context changes.  It is deliberately independent from the UI
     * interaction counter: ordinary key presses should not silently drop a
     * legitimate emoji-history write just because the worker was busy.
     */
    private val personalizationWriteGeneration = AtomicLong(0L)

    init {
        // InputMethodService selects Theme_InputMethod during onCreate and
        // does not apply the manifest's component theme to its SoftInputWindow.
        // Set the MaterialComponents-compatible theme before that lifecycle
        // step so MaterialButton can be inflated safely on every API level.
        setTheme(R.style.Theme_ZeroInput_InputMethod)
    }

    override fun onCreate() {
        super.onCreate()
        refreshConfiguredSettings()
        privateDraftDefault = graph.settings.privateDraftEnabled
        androidx.core.content.ContextCompat.registerReceiver(this, screenOff,
            android.content.IntentFilter(Intent.ACTION_SCREEN_OFF), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        screenOffRegistered = true
        pasteConsentObserver = graph.securePaste.observe { bindPasteConsent(authenticationFinished = true) }
        expressionObserver = graph.observeExpressions {
            mainHandler.post {
                personalExpressionCache = PersonalExpressionsUi()
                personalExpressionRevision = -1L
                inputView?.let(::renderLocalPanels)
            }
        }
        graph.clipboardGuard.attachIme()
        clipboardGuardObserver = graph.clipboardGuard.observe { state ->
            inputView?.renderClipboardGuard(state.options.listening && state.options.keyboardReminder, state.ticket != null)
            inputView?.let { it.renderImportAvailable(state.options.foregroundImport && eligibleForClipboardImport(it)) }
        }
        engineWarmupDelivery = EngineWarmupResultDelivery(
            post = { runnable -> mainHandler.post(runnable) },
            removePosted = mainHandler::removeCallbacks,
            deliver = ::handleEngineWarmupResult,
        )
        engineWarmupCoordinator = EngineWarmupCoordinator(
            executor = graph.engineExecutor,
            prepare = graph::prepareEngine,
            dispatch = { result ->
                // Engine results are never applied from the worker.  Keeping
                // the handoff on the IME looper makes controller state and
                // InputConnection ownership single-threaded.
                val delivery = engineWarmupDelivery
                if (delivery != null) {
                    delivery.offer(result)
                } else {
                    (result as? EngineWarmupResult.Prepared)?.engine?.close()
                }
            },
        )
        // Language-pack discovery is deliberately asynchronous.  If the IME
        // starts before discovery completes, retry the selected pack when the
        // registry publishes its snapshot instead of silently sticking to the
        // base engine for the lifetime of the session.
        languagePackObserver = graph.addLanguagePackListener {
            mainHandler.post {
                val session = activeSession ?: return@post
                // Pack enable/disable/delete may be initiated from Settings
                // while this IME session remains alive.  Reconciliation can
                // replace the engine, so invalidate any pending authenticated
                // action tied to the old UI/engine state first.
                invalidateAiRequest()
                inputView?.clearExpressionSession()
                registerInteraction()
                reconcileLanguagePackSession(session)
            }
        }
        aiObserver = graph.observeAiConfiguration { mainHandler.post { invalidateAiRequest() } }
        localModelObserver = graph.localModels.observe { mainHandler.post {
            inputView?.let(::renderDictationAvailability)
            if (inputView?.isAiOpen == true) aiWorkbench.refreshModels()
        } }
        settingsObserver = graph.settings.addChangeListener(::handleSettingsChange)
        aiThinkingObserver = graph.settings.observeAiThinkingVisibility { inputView?.setAiThinkingVisible(it) }
        personalCandidatesObserver = graph.personalization.observeChanges {
            val expected = activeSession
            mainHandler.post {
                if (expected != null && activeSession === expected && inputViewActive &&
                    expected.connectionBinding.resolve(currentInputConnection) != null) {
                    syncSessionPrivacy()
                    expected.controller.refreshPersonalization()
                }
            }
        }
        personalizationObserver = graph.addPersonalizationListener {
            invalidatePersonalizationSessionWork()
            mainHandler.post {
                // Clearing personal data changes the visible candidate/history
                // state. Invalidate actions started before the clear.
                if (activeSession != null) registerInteraction()
                inputView?.clearExpressionSession()
                activeSession?.controller?.reset()
                inputView?.let(::renderLocalPanels)
            }
        }
        runtimeObserver = graph.rime.runtime.addStateListener { state ->
            mainHandler.post {
                val session = activeSession ?: return@post
                // A session opened while native Rime was warming up starts on
                // the safe fallback engine.  Prepare the native replacement
                // off the IME thread and install it only when the context is
                // still current.
                if (state == RimeRuntimeState.READY) scheduleEngineWarmup(session, force = true)
                renderEngineStatus()
            }
        }
    }

    private fun handleSettingsChange() {
        // Revoke queued work before posting UI reconciliation; settings can also
        // change while an authentication activity owns the foreground.
        val previousPrivacy = configuredPrivacy
        clipboardCopy.cancel()
        privateDraft.invalidate()
        textStego?.invalidate()
        refreshConfiguredSettings()
        val privateDefaultChanged = privateDraftDefault != graph.settings.privateDraftEnabled
        privateDraftDefault = graph.settings.privateDraftEnabled
        if (previousPrivacy != configuredPrivacy) {
            invalidatePendingPersonalization()
        } else {
            invalidatePersonalizationSessionWork()
        }
        handwritingCoordinator?.invalidate()
        graph.aiCoordinator.invalidate()
        graph.aiDataGeneration.invalidate()
        mainHandler.post {
            val reopenDraft = inputView?.isPrivateDraftOpen == true || privateDefaultChanged
            inputView?.closeAuxiliaryInput()
            inputView?.renderPrivateDraftSetting(graph.settings.privateDraftEnabled)
            invalidateAiRequest()
            inputView?.clearExpressionSession()
            registerInteraction()
            inputView?.let(::renderDictationAvailability)
            inputView?.cancelPendingGestures()
            inputView?.clearHandwriting()
            controller?.clearModelRanking()
            refreshKeyboardAppearance()
            // These visual/input preferences are independent of privacy policy.
            // Push them directly so an existing keyboard reflects changes without
            // requiring an editor/session recreation.
            inputView?.configureSoundEffects(configuredSoundEffects)
            inputView?.configurePairedSymbols(configuredPairedSymbols)
            updateScreenCapturePolicy()
            val session = activeSession ?: return@post
            syncSessionPrivacy()
            if (pendingVisibleWarmup == null) session.controller.requestAssociationWarmup()
            reconcileChineseOptions()
            scheduleEngineWarmup(session)
            if (session.controller.state.language != configuredLanguage ||
                session.controller.state.languagePackKey != configuredLanguagePackKey
            ) {
                reconcileLanguagePackSession(session)
            }
            inputView?.let(::renderLocalPanels)
            if (reopenDraft) openDefaultPrivateDraft()
        }
    }

    override fun onCreateInputView(): View {
        glideInput?.invalidate()
        invalidateAiRequest()
        handwritingCoordinator?.invalidate()
        controller?.invalidateWordAssociations()
        modelRanking.invalidate()
        appearanceBinding.close()
        inputView?.closeAuxiliaryInput()
        inputView?.release()
        val appearance = graph.settings.keyboardAppearance
        val view = ZeroInputView(dev.zeroinput.ime.settings.KeyboardThemeContext.create(this, appearance.theme))
        currentAppearance = appearance
        appearanceBinding.apply(view, appearance)
        view.configureSoundEffects(configuredSoundEffects)
        view.configurePairedSymbols(configuredPairedSymbols)
        view.configureGlide(graph.settings.glideTypingEnabled)
        currentInputEditorInfo?.let { view.startEditor(dev.zeroinput.ime.core.EditorInputOptions.from(it)) }
        inputView = view
        if (pendingVisibleWarmup != null && inputViewActive) deferVisibleWarmup()
        updateScreenCapturePolicy()
        bindView(view)
        renderLocalPanels(view)
        controller?.state?.let(view::renderSession)
        renderEngineStatus()
        view.renderAi(AiStreamEvent.Completed(""))
        openDefaultPrivateDraft()
        return keyboardWindow.wrap(view)
    }

    private fun refreshKeyboardAppearance() {
        keyboardWindow.refresh()
        inputView?.configureGlide(graph.settings.glideTypingEnabled)
        if (inputView == null || currentAppearance == graph.settings.keyboardAppearance) return
        setInputView(onCreateInputView())
        updateNavigationBarAppearance()
    }

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        val preserveKeyboardPage = restarting && activeSession != null && activeSession?.packageName == attribute.packageName
        endInputSession(reset = false)
        clipboardCopy.editorStarted(pasteEditorIdentity(attribute))
        val token = ++sessionSequence
        val connectionBinding = SessionConnectionBinding(currentInputConnection)
        val currentSubtype = getSystemService(InputMethodManager::class.java)?.currentInputMethodSubtype
        // System authentication can bind a text password, a numeric PIN and an empty editor
        // in succession. A settings write on any of them would revoke the pending operation.
        val subtypeLanguage = if (editorPrivacy.evaluate(attribute, configuredPrivacy).isSensitive) null
            else languageForSubtype(currentSubtype)
        val initialLanguage = subtypeLanguage ?: graph.settings.lastLanguage
        if (subtypeLanguage != null && subtypeLanguage != graph.settings.lastLanguage) {
            // Android can deliver the subtype callback before this lifecycle
            // method, or omit it while restoring an IME. Persist the system's
            // choice so later key/settings callbacks cannot switch the session
            // back to the previous language. A pack selected for the old
            // language is no longer valid in that case.
            graph.settings.selectBuiltInLanguage(subtypeLanguage)
            refreshConfiguredSettings()
        }
        val initialPackKey = graph.settings.lastLanguagePackKey
        sessionChineseOptions = configuredChineseOptions
        val discardPredictions = {
            glideInput?.invalidate()
            modelRanking.invalidate()
        }
        val editor = AndroidEditorConnection(attribute.initialSelStart, attribute.initialSelEnd,
            onCommitted = { committed ->
                modelRanking.committed(committed)
                if (committed != null && activeSession?.controller?.state?.privacy?.isSensitive != true) {
                    inputView?.announceCommittedText(committed)
                }
            }, onContextInvalidated = {
                discardPredictions()
                if (activeSession?.token == token) controller?.invalidateWordAssociations()
            }, onTextRejected = discardPredictions, confirmationGeneration = personalizationWriteGeneration::get) {
            if (activeSession?.token == token) connectionBinding.resolve(currentInputConnection) else null
        }
        editorConnection = editor
        val newController = InputSessionController(
            connection = editor,
            // The first frame must not wait for librime construction or a
            // language-pack dictionary scan.  The warm-up coordinator will
            // replace this in-memory engine when the worker is ready.
            engineProvider = graph::createImmediateEngine,
            personalization = graph.personalization,
            onStateChanged = { state ->
                val enteredEnglish = inputView?.acceptsSentenceCase == false
                inputView?.renderSession(state)
                if (enteredEnglish && inputView?.acceptsSentenceCase == true) refreshSentenceCase()
                if (!state.canReconvert) {
                    mainHandler.removeCallbacks(reconversionExpiry)
                    reconversionExpiryScheduled = false
                } else if (!reconversionExpiryScheduled) {
                    reconversionExpiryScheduled = true
                    mainHandler.postDelayed(reconversionExpiry, 30_000)
                }
                renderEngineStatus()
                refreshModelRanking()
            },
            languagePackProvider = { null },
            languagePackDiscoveryComplete = graph::isLanguagePackDiscoveryComplete,
            deferHeavyEngineCreation = true,
            nextWordPredictor = graph.nextWordPredictor,
            kaomojiCandidates = kaomojiCandidates,
            onAssociationWarmup = graph::requestAssociationWarmup,
            wordAssociationsEnabled = { inputViewActive && configuredWordAssociations &&
                configuredPrivacy.learningEnabled && !configuredPrivacy.incognitoMode &&
                activeSession?.token == token && connectionBinding.resolve(currentInputConnection) != null },
            personalPromotionThreshold = { graph.settings.personalPromotionThreshold },
            learnFromCommittedText = { graph.settings.learnFromCommittedText },
        )
        val session = InputSession(token, newController, connectionBinding, attribute.packageName, currentSubtype)
        activeSession = session
        controller = newController
        inputView?.startEditor(dev.zeroinput.ime.core.EditorInputOptions.from(attribute), restarting = preserveKeyboardPage)
        newController.start(
            editorInfo = attribute,
            initialLanguage = initialLanguage,
            privacyConfiguration = configuredPrivacy,
            languagePackKey = initialPackKey,
        )
        if (pendingVisibleWarmup == null) newController.requestAssociationWarmup()
        scheduleEngineWarmup(session, force = true)
        inputView?.let(::renderLocalPanels)
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        graph.stegoHandoff.observePasteEditor(pasteEditorIdentity(info))
        inputViewActive = true
        inputView?.closeHandwriting()
        refreshKeyboardAppearance()
        deferVisibleWarmup()
        inputView?.let { appearanceBinding.apply(it, graph.settings.keyboardAppearance) }
        if (graph.clipboardGuard.state.status in setOf(
                dev.zeroinput.ime.clipboardguard.ClipboardGuardStatus.UNAVAILABLE,
                dev.zeroinput.ime.clipboardguard.ClipboardGuardStatus.BLOCKED,
                dev.zeroinput.ime.clipboardguard.ClipboardGuardStatus.FAILED,
            )) graph.clipboardGuard.retryMonitoring()
        updateNavigationBarAppearance()
        syncSessionPrivacy()
        if (graph.settings.localDictationEnabled) graph.localModels.refresh()
        inputView?.let(::renderLocalPanels)
        bindPasteConsent()
        bindCopyConfirmation()
        openDefaultPrivateDraft()
        refreshSentenceCase(info.initialCapsMode.takeIf { !restarting && info.initialSelStart == info.initialSelEnd })
    }

    private fun refreshSentenceCase(initialMode: Int? = null) {
        sentenceCase.cancel()
        val view = inputView ?: return
        val session = activeSession ?: return
        val info = currentInputEditorInfo ?: return
        val connection = session.connectionBinding.resolve(currentInputConnection) ?: return
        if (!inputViewActive || !view.acceptsSentenceCase ||
            !dev.zeroinput.ime.input.EditorSentenceCase.supported(info.inputType)) {
            view.applySentenceCase(false)
            return
        }
        val hint = android.text.TextUtils.CAP_MODE_SENTENCES
        if (initialMode != null && initialMode and hint != 0) {
            view.applySentenceCase(true)
            return
        }
        view.applySentenceCase(false)
        val interaction = interactionSequence
        sentenceCase.query(connection, mainHandler) { uppercase ->
            if (inputViewActive && inputView === view && interaction == interactionSequence &&
                view.acceptsSentenceCase && isSessionActive(session, connection)) view.applySentenceCase(uppercase)
        }
    }

    private fun deferVisibleWarmup() {
        val view = inputView
        val request = object : Runnable {
            override fun run() {
                if (pendingVisibleWarmup !== this || !inputViewActive || view !== inputView) return
                pendingVisibleWarmup = null
                controller?.requestAssociationWarmup()
                activeSession?.let { scheduleEngineWarmup(it) }
            }
        }
        pendingVisibleWarmup = request
        // The visible keyboard already accepts keys on its in-memory engine.
        // Let its first traversal finish before background preparation competes for CPU.
        if (view == null) mainHandler.post(request)
        else view.doOnPreDraw { mainHandler.post(request) }
    }

    private fun updateNavigationBarAppearance() {
        val imeWindow = window?.window ?: return
        val isNight = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(imeWindow, imeWindow.decorView).isAppearanceLightNavigationBars = !isNight
        val context = inputView?.context ?: this
        @Suppress("DEPRECATION")
        imeWindow.navigationBarColor = com.google.android.material.color.MaterialColors.getColor(context,
            com.google.android.material.R.attr.colorSurface, android.graphics.Color.BLACK)
    }

    override fun onFinishInput() {
        endInputSession(reset = true)
        inputView?.let(::renderLocalPanels)
        super.onFinishInput()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        cancelLocalDictation()
        clipboardGuide.close()
        editorConnection?.cancelCommitConfirmation()
        textStego?.close()
        graph.stegoHandoff.leavePasteEditor()
        cancelDeviceAgentTask()
        appearanceBinding.close()
        glideInput?.invalidate()
        handwritingCoordinator?.invalidate()
        inputView?.closeHandwriting()
        controller?.invalidateWordAssociations()
        modelRanking.invalidate()
        controller?.clearModelRanking()
        controller?.invalidateReconversion()
        inputView?.cancelPendingGestures()
        sentenceCase.cancel()
        inputViewActive = false
        pendingVisibleWarmup = null
        inputView?.closeAuxiliaryInput()
        aiDraft.close()
        deviceAgentDraft.close()
        inputView?.setAiDeviceAgentMode(false)
        cancelSecureClipboardRequest()
        clipboardCopy.leaveEditor()
        inputView?.renderCopyConfirmation(null)
        invalidateAiRequest()
        graph.securePaste.leaveEditor()
        inputView?.renderPasteConfirmation(false)
        inputView?.renderCopySelectionAvailable(false)
        invalidatePendingPersonalization()
        clearLocalPanelCaches()
        inputView?.renderExpressions(false, PersonalExpressionsUi(), emptyList())
        super.onFinishInputView(finishingInput)
    }

    override fun onUnbindInput() {
        // A client can disappear without a new editor starting immediately.
        // Invalidate the session here as well so pending authentication can
        // never target a connection that is no longer owned by that client.
        endInputSession(reset = false)
        inputView?.let(::renderLocalPanels)
        super.onUnbindInput()
    }

    override fun onDestroy() {
        cancelLocalDictation()
        localModelObserver?.close()
        localModelObserver = null
        clipboardGuide.close()
        graph.stegoHandoff.cancelPaste()
        clipboardCopy.cancel()
        inputView?.closeAuxiliaryInput()
        shapeLookup.close()
        privateDraft.close()
        textStego?.close()
        textStego = null
        privateDraftToggle?.close()
        privateDraftToggle = null
        if (screenOffRegistered) unregisterReceiver(screenOff)
        screenOffRegistered = false
        cancelDeviceAgentTask()
        if (aiPageBinding.isInitialized()) aiPages.close()
        appearanceBinding.close()
        searchDraft.close()
        glideInput?.close()
        glideInput = null
        keyboardWindow.close()
        aiObserver?.close()
        aiObserver = null
        aiDraft.close()
        deviceAgentDraft.close()
        pasteConsentObserver?.close()
        pasteConsentObserver = null
        graph.securePaste.leaveEditor()
        modelRanking.close()
        handwritingCoordinator?.close()
        handwritingCoordinator = null
        expressionObserver?.close()
        expressionObserver = null
        clipboardGuardObserver?.close()
        clipboardGuardObserver = null
        graph.clipboardGuard.detachIme()
        endInputSession(reset = false)
        languagePackObserver?.close()
        languagePackObserver = null
        settingsObserver?.close()
        aiThinkingObserver?.close()
        settingsObserver = null
        personalizationObserver?.close()
        personalizationObserver = null
        personalCandidatesObserver?.close()
        personalCandidatesObserver = null
        runtimeObserver?.close()
        runtimeObserver = null
        // Close the owner of results already posted to the main looper before
        // removing callbacks.  Otherwise a removed callback could orphan a
        // prepared native engine after the coordinator has released it.
        engineWarmupDelivery?.close()
        engineWarmupDelivery = null
        engineWarmupCoordinator?.close()
        engineWarmupCoordinator = null
        cancelSecureClipboardRequest()
        sentenceCase.close()
        secureClipboardExecutor.shutdownNow()
        selectionReader.close()
        BoundedExecutors.purge(secureClipboardExecutor)
        localPanelTask?.cancel(true)
        clipboardIndex.clear()
        BoundedExecutors.purge(localDataExecutor)
        localDataExecutor.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
        inputView?.release()
        inputView = null
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        // System credential windows can route a key through the old IME binding.
        if (privateDraftToggle != null || graph.securePaste.isAuthenticating || clipboardCopy.isAuthenticating) {
            return super.onKeyDown(keyCode, event)
        }
        if (keyCode == android.view.KeyEvent.KEYCODE_BACK && isInputViewShown && inputView?.canNavigateBack == true) {
            if (event.repeatCount == 0) event.startTracking()
            return true
        }
        // Hardware keyboards deliver the same key path as touch keys. Keep
        // repeat events in the composition so held backspace and key repeat
        // remain useful instead of falling through to the system editor.
        val session = activeSession
        if (session?.connectionBinding?.resolve(currentInputConnection) != null &&
            !event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed) {
            val action = when (keyCode) {
                android.view.KeyEvent.KEYCODE_DEL -> KeyboardAction.Backspace
                android.view.KeyEvent.KEYCODE_ENTER -> KeyboardAction.Enter
                android.view.KeyEvent.KEYCODE_SPACE -> KeyboardAction.Space
                else -> event.unicodeChar.takeIf {
                    Character.isValidCodePoint(it) && it !in 0xD800..0xDFFF && !Character.isISOControl(it)
                }?.let {
                    val value = String(Character.toChars(it))
                    if (value.length == 1 && value[0].isLetter()) KeyboardAction.Text(value)
                    else KeyboardAction.LiteralText(value)
                }
            }
            if (action != null) {
                val view = inputView?.takeIf { inputViewActive && isInputViewShown }
                if (view != null) {
                    view.dispatchKeyboardAction(action)
                } else {
                    if (action is KeyboardAction.Text && !hardwareEngineDemand) {
                        hardwareEngineDemand = true
                        syncSessionPrivacy()
                        scheduleEngineWarmup(session)
                    }
                    handleKeyboardAction(action)
                }
                return true
            }
        }
        if (inputViewActive && inputView?.let {
                it.isPrivateDraftOpen || it.isTextStegoOpen || it.isShapeLookupOpen || it.isSearchEditing || it.isAiOpen
            } == true &&
            (event.isPrintingKey || keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
                keyCode == android.view.KeyEvent.KEYCODE_DEL || keyCode == android.view.KeyEvent.KEYCODE_FORWARD_DEL ||
                keyCode == android.view.KeyEvent.KEYCODE_TAB)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (privateDraftToggle != null || graph.securePaste.isAuthenticating || clipboardCopy.isAuthenticating) {
            return super.onKeyUp(keyCode, event)
        }
        if (keyCode == android.view.KeyEvent.KEYCODE_BACK && isInputViewShown && event.isTracking && !event.isCanceled) {
            if (inputView?.isTextStegoOpen == true && textStego?.dismissOptions() == true) return true
            if (inputView?.navigateBack() == true) return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int) {
        val session = activeSession ?: return
        val editor = editorConnection ?: return
        val connection = session.connectionBinding.resolve(currentInputConnection) ?: return
        if (!isSessionActive(session, connection)) return
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (!isSessionActive(session, connection) || editorConnection !== editor) return
        if (editor.updateSelection(newSelStart, newSelEnd, candidatesStart, candidatesEnd,
                oldSelStart, oldSelEnd)) {
            if (!isSessionActive(session, connection) || editorConnection !== editor) return
            cancelLocalDictation()
            handwritingCoordinator?.invalidate()
            inputView?.clearHandwriting()
            if (inputView?.isAiOpen == true) {
                // A cursor move revokes insertion and the entire turn. In the same eligible
                // editor the empty local workspace can stay visible without switching panels.
                val keepPanel = aiWorkbench.localMode && inputView?.isAiDeviceAgentMode == false &&
                    aiAllowed() && isDeviceUnlocked()
                invalidateAiRequest(keepLocalPanel = keepPanel)
            }
            if (inputView?.isPrivateDraftOpen == true) registerInteraction()
            if (inputView?.isTextStegoOpen == true) {
                Toast.makeText(this, R.string.stego_selection_cleared, Toast.LENGTH_LONG).show()
                textStego?.close()
                inputView?.closeAuxiliaryInput()
                updateScreenCapturePolicy()
            }
            cancelSecureClipboardRequest()
            clipboardCopy.selectionChanged()
            graph.securePaste.editorChanged(pasteEditorIdentity())
            graph.stegoHandoff.cancelPaste()
            controller?.clearModelRanking()
            controller?.finishCompositionForCursorMove()
            controller?.invalidateReconversion()
        }
        if (newSelStart >= 0 && newSelStart == newSelEnd && candidatesStart < 0 && candidatesEnd < 0) {
            refreshSentenceCase()
        } else {
            sentenceCase.cancel()
            inputView?.applySentenceCase(false)
        }
    }

    /**
     * ZeroInput is a touch-first keyboard. Some Android 16 devices expose a
     * physical/virtual qwerty configuration even when no usable hardware
     * keyboard is attached; the framework default would then skip creating
     * the input view entirely.
     */
    override fun onEvaluateInputViewShown(): Boolean {
        // Keep the framework bookkeeping while overriding the hard-keyboard
        // heuristic for touch-first devices.
        super.onEvaluateInputViewShown()
        return true
    }

    /**
     * The default implementation also suppresses implicit show requests when
     * a hard-keyboard configuration is reported. Returning true keeps the
     * IME window available after switching from system settings and on OEM
     * builds that report that configuration conservatively.
     */
    override fun onShowInputRequested(flags: Int, configChange: Boolean): Boolean = true

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        keyboardWindow.computeInsets(outInsets)
    }

    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype?) {
        // Android may deliver the subtype already read in onStartInput after generation began.
        // A duplicate must not close an offline model picker or interrupt local generation.
        val session = activeSession
        // The system also announces a subtype while binding the IME, before it supplies an editor.
        // Let onStartInput reconcile it once the editor type is known.
        val changed = session?.subtype != null && newSubtype != session.subtype
        val language = if (session != null && (changed || !session.controller.state.privacy.isSensitive))
            languageForSubtype(newSubtype) else null
        val duplicateLocal = session != null && language != null && newSubtype == session.subtype &&
            language == session.controller.state.language && language == graph.settings.lastLanguage &&
            inputView?.isAiDeviceAgentMode == false && aiAllowed() && isDeviceUnlocked() &&
            (aiWorkbench.localMode || inputView?.isAiEditing == true && graph.aiConfigurationSnapshot()?.networkAllowed == false)
        session?.subtype = newSubtype
        val reopenDraft = inputView?.isPrivateDraftOpen == true
        inputView?.closeAuxiliaryInput()
        inputView?.clearExpressionSession()
        if (!duplicateLocal) invalidateAiRequest()
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        // A subtype change is an input-surface interaction even when the
        // locale is not one of our built-in labels.  It must invalidate a
        // pending authenticated paste just like a keyboard-page change.
        registerInteraction()
        invalidatePendingPersonalization()
        language?.let(::switchTo)
        activeSession?.let { scheduleEngineWarmup(it, force = true) }
        if (reopenDraft) openDefaultPrivateDraft()
    }

    private fun bindView(view: ZeroInputView) {
        val glide = glideInput ?: dev.zeroinput.ime.glide.GlideInputBinding(applicationContext, mainHandler,
            identity = ::glideIdentity, controller = { controller },
            beforeAction = { registerInteraction(); syncSessionPrivacy() }).also { glideInput = it }
        glide.bind(view)
        bindHandwritingView(view)
        bindInputActions(view)
        bindLocalPanelActions(view)
        bindSearchInput(view)
        bindAiView(view)
    }

    private fun bindSearchInput(view: ZeroInputView) {
        view.onSearchVisibilityChanged = { open ->
            searchDraft.close()
            if (open && searchInputAvailable()) searchDraft.start(
                controller?.state?.language ?: InputLanguage.CHINESE,
                sessionChineseOptions.copy(keyboardLayout = ChineseKeyboardLayout.FULL, doublePinyinScheme = DoublePinyinScheme.OFF),
            )
        }
        view.onSearchAction = { action ->
            registerInteraction()
            syncSessionPrivacy()
            if (searchInputAvailable()) searchDraft.handle(action)
        }
    }

    private fun searchInputAvailable(): Boolean = inputViewActive && inputView?.isSearchEditing == true &&
        activeSession?.connectionBinding?.resolve(currentInputConnection) != null

    private fun bindHandwritingView(view: ZeroInputView) {
        view.onHandwritingStrokesChanged = { strokes ->
            try {
                if (!canUseHandwriting(view)) {
                    handwritingCoordinator?.invalidate()
                } else handwriting().request(strokes)
            } finally { strokes.forEach { it.fill(0f) } }
        }
        view.onHandwritingCandidateSelected = ::commitHandwriting
        view.onHandwritingVisibilityChanged = { open ->
            handwritingCoordinator?.invalidate()
            if (open) {
                modelRanking.invalidate()
                controller?.finishCompositionForCursorMove()
                if (canUseHandwriting(view)) handwriting().checkResources {
                    graph.publicResources.list().any { status ->
                        status.pack.id == PublicResourceCatalog.HANDWRITING_ID && status.enabled &&
                            (status.downloaded || status.bundled)
                    }
                }
            }
            updateScreenCapturePolicy()
        }
        view.onHandwritingResourcesRequested = {
            if (canUseHandwriting(view) && isDeviceUnlocked()) {
                registerInteraction()
                view.closeHandwriting()
                requestHideSelf(0)
                startActivity(Intent(this, DictionaryManagerActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(DictionaryManagerActivity.EXTRA_HANDWRITING_RESOURCE, true))
            }
        }
    }

    private fun canUseHandwriting(view: ZeroInputView): Boolean =
        view === inputView && inputViewActive && view.isHandwritingOpen &&
            activeSession?.connectionBinding?.resolve(currentInputConnection) != null

    private fun bindInputActions(view: ZeroInputView) {
        val guard = graph.clipboardGuard.state
        view.renderClipboardGuard(guard.options.listening && guard.options.keyboardReminder, guard.ticket != null)
        view.onClipboardGuardRequested = {
            registerInteraction()
            launchActivity(ClipboardGuardSettingsActivity::class.java)
        }
        view.onTouchStarted = modelRanking::interaction
        view.onTouchFinished = ::refreshModelRanking
        view.onUserInteraction = { modelRanking.invalidate(); registerInteraction(); syncSessionPrivacy() }
        view.onToolsNavigation = {
            modelRanking.invalidate()
            registerInteraction(preserveReconversion = true)
            syncSessionPrivacy()
        }
        view.onKeyboardAction = ::handleKeyboardAction
        view.onHideKeyboardRequested = { if (view === inputView && inputViewActive) requestHideSelf(0) }
        view.onCommitRecoveryRequested = recoverCommit@{ expected, action ->
            val session = activeSession ?: return@recoverCommit
            if (view !== inputView || !inputViewActive || session.controller.state !== expected ||
                session.connectionBinding.resolve(currentInputConnection) == null) return@recoverCommit
            registerInteraction(preserveWordAssociations = true)
            syncSessionPrivacy()
            if (activeSession === session && session.connectionBinding.resolve(currentInputConnection) != null) {
                session.controller.recoverPendingCommit(expected, action)
                retryEngineWarmupIfIdle()
            }
        }
        view.onClearCompositionRequested = clearComposition@{
            if (view.isTextStegoOpen) return@clearComposition textStego?.clearComposition() == true
            if (view.isPrivateDraftOpen) return@clearComposition privateDraft.clearComposition()
            if (view.isShapeLookupOpen) return@clearComposition false
            if (view.isSearchEditing) return@clearComposition searchDraft.clearComposition()
            if (view.isAiOpen) return@clearComposition aiDraft.clearComposition()
            registerInteraction()
            val hadComposition = controller?.state?.snapshot?.isComposing == true
            syncSessionPrivacy()
            val composing = controller?.state?.snapshot?.isComposing == true
            if (composing) controller?.reset()
            maybeReloadEngine()
            hadComposition || composing
        }
        view.onEngineRetryRequested = ::retryEngine
        view.onFuzzySettingsRequested = {
            invalidateAiRequest()
            registerInteraction()
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(MainActivity.EXTRA_FUZZY_SETTINGS, true))
        }
        view.onFuzzySwitchRequested = {
            registerInteraction()
            val current = configuredChineseOptions
            graph.settings.chineseInputOptions = current.withAllFuzzy(current.effectiveFuzzyPinyinMask == 0)
            refreshConfiguredSettings()
            reconcileChineseOptions()
        }
        view.onScriptSwitchRequested = {
            registerInteraction()
            val current = configuredChineseOptions
            graph.settings.chineseInputOptions = current.copy(script =
                if (current.script == dev.zeroinput.engine.api.ChineseScript.SIMPLIFIED)
                    dev.zeroinput.engine.api.ChineseScript.TRADITIONAL
                else dev.zeroinput.engine.api.ChineseScript.SIMPLIFIED)
            refreshConfiguredSettings()
            reconcileChineseOptions()
        }
        view.onCandidateSelected = { index, id -> handleControllerCommand(InputCommand.SelectCandidate(index, id)) }
        view.onReconvertRequested = { handleControllerCommand(InputCommand.ReconvertLast) }
        view.onUndoSelectionRequested = { handleControllerCommand(InputCommand.UndoSelection) }
        view.onCompositionSelection = { selection, input ->
            handleControllerCommand(InputCommand.SelectComposition(selection, input))
        }
        view.onReadingSelected = { handleControllerCommand(InputCommand.SelectReading(it)) }
        view.onLayoutSwitchRequested = {
            registerInteraction()
            val options = configuredChineseOptions
            graph.settings.chineseInputOptions = options.copy(keyboardLayout =
                if (options.keyboardLayout == ChineseKeyboardLayout.FULL) ChineseKeyboardLayout.NINE_KEY else ChineseKeyboardLayout.FULL)
            refreshConfiguredSettings()
            reconcileChineseOptions()
            activeSession?.let { scheduleEngineWarmup(it) }
        }
        view.onCandidatePageChanged = { handleControllerCommand(InputCommand.ChangeCandidatePage(it)) }
    }

    private fun bindLocalPanelActions(view: ZeroInputView) {
        view.onDictationPress = ::beginLocalDictation
        view.onDictationRelease = { released ->
            if (dictationDelegate.isInitialized()) { if (released) dictation.release() else dictation.cancel() }
        }
        view.renderPrivateDraftSetting(graph.settings.privateDraftEnabled)
        bindTextStego(view)
        view.onPrivateDraftRequested = { enabled -> requestPrivateDraft(view, enabled) }
        view.onPrivateDraftVisibilityChanged = { visible ->
            if (!visible) privateDraft.hide()
            else if (canUsePrivateDraft(view)) {
                controller?.reset()
                privateDraft.open(view, controller?.state?.language ?: InputLanguage.CHINESE, sessionChineseOptions)
            } else view.closeAuxiliaryInput()
        }
        view.onPrivateDraftPreview = privateDraft::toggleVisibility
        view.onPrivateDraftFinished = privateDraft::finish
        view.onShapeVisibilityChanged = { visible ->
            if (!visible) shapeLookup.hide()
            else if (canUseShapeLookup(view)) {
                controller?.reset()
                shapeLookup.open(view)
            } else view.returnToKeyboard()
        }
        view.onShapeAction = shapeLookup::type
        view.onShapeChoice = shapeLookup::choose
        view.onShapeReset = shapeLookup::resetSelection
        view.onEmojiSelected = ::commitEmoji
        view.onExpressionFavoriteRequested = ::setExpressionFavorite
        view.onExpressionManagementRequested = { id ->
            registerInteraction()
            syncSessionPrivacy()
            if (activeSession?.controller?.state?.privacy?.personalizationAllowed == true) {
                startActivity(Intent(this, ExpressionManagerActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(ExpressionManagerActivity.EDIT_ID, id))
            }
        }
        view.onSecureClipboardSelected = ::unlockAndCommitSecureItem
        view.onCopySelectionRequested = ::copySelectedText
        view.onCopyConfirmationAction = ::actOnCopyConfirmation
        view.onCopyConfirmationCancelled = { registerInteraction(); view.returnToKeyboard() }
        view.onPasteConfirmed = ::confirmSecurePaste
        view.onPasteCancelled = { registerInteraction(); inputView?.returnToKeyboard() }
        view.onSettingsRequested = {
            invalidateAiRequest()
            registerInteraction()
            launchActivity(MainActivity::class.java)
        }
        view.onClipboardImportRequested = {
            syncSessionPrivacy()
            if (view.isSecureClipboardOpen && graph.settings.secureClipboardEnabled &&
                graph.clipboardGuardPreferences.options.foregroundImport && eligibleForClipboardImport(view)) {
                registerInteraction()
                launchActivity(dev.zeroinput.ime.clipboard.ForegroundClipboardImportActivity::class.java)
            }
        }
        view.onSecureClipboardManagementRequested = {
            registerInteraction()
            launchActivity(SecureClipboardManagerActivity::class.java)
        }
        view.onSecureClipboardReloadRequested = {
            if (view === inputView && inputViewActive && view.isSecureClipboardOpen) {
                registerInteraction()
                syncSessionPrivacy()
                refreshClipboardIndex(view, retry = true)
            }
        }
    }

    private fun bindAiView(view: ZeroInputView) {
        view.onAiSubmit = { action, input, target -> submitAiRequest(action, input, target) }
        view.onAiUseDraftSelection = { source, start, end ->
            useSelectedAiDraftText(source, start, end)
        }
        view.onAiCandidateSelected = { index, id ->
            if (view.isAiDeviceAgentMode) deviceAgentDraft.command(InputCommand.SelectCandidate(index, id))
            else handleControllerCommand(InputCommand.SelectCandidate(index, id))
        }
        view.onAiCandidatePageChanged = { direction ->
            if (view.isAiDeviceAgentMode) deviceAgentDraft.command(InputCommand.ChangeCandidatePage(direction))
            else handleControllerCommand(InputCommand.ChangeCandidatePage(direction))
        }
        view.onAiDraftChanged = {
            syncSessionPrivacy()
            if (inputView?.isAiEditing == true && aiAllowed()) { aiWorkbench.stop(); aiDraft.handle(it) }
        }
        bindAiContextView(view)
        view.onAiCancel = {
            if (view.isAiDeviceAgentMode) exitDeviceAgentTaskMode() else cancelAiRequest()
        }
        view.onAiDeviceAgentDraftChanged = { action ->
            syncSessionPrivacy()
            if (view.isAiDeviceAgentMode && aiAllowed()) deviceAgentDraft.handle(action)
        }
        view.onAiDeviceAgentTaskSubmitted = ::startDeviceAgentTask
        view.onAiInsert = { value, includeThinking, sections -> insertAiResult(value, includeThinking, sections) }
        view.onAiThinkingVisibilityChanged = { graph.settings.aiThinkingVisible = it }
        view.setAiThinkingVisible(graph.settings.aiThinkingVisible)
        view.onAiReasoningModeChanged = aiWorkbench::setReasoningMode
        view.onAiConversationsRequested = { aiWorkbench.refreshConversations() }
        view.onAiConversationSelected = {
            aiNameEditor.reset(); aiPages.invalidate()
            clearAiAttachments(); aiDraft.clear(); aiWorkbench.selectConversation(it)
        }
        view.onAiConversationDeleted = {
            aiNameEditor.cancel(); aiPages.invalidate(); aiWorkbench.deleteConversation(it)
        }
        view.onAiNewConversation = {
            syncSessionPrivacy()
            if (aiAllowed()) {
                aiNameEditor.reset(); aiPages.invalidate()
                clearAiAttachments(); aiWorkbench.newConversation(); aiDraft.clear()
            }
        }
        view.onAiModelSelected = { model ->
            syncSessionPrivacy()
            if (aiWorkbench.selectModel(model)) {
                aiNameEditor.reset(); aiPages.invalidate(); clearAiAttachments(); aiDraft.clear()
            }
        }
        view.onAiModelModeSelected = { local -> selectAiModelMode(view, local) }
        view.onLocalModelSettings = {
            syncSessionPrivacy()
            if (aiAllowed()) launchActivity(dev.zeroinput.ime.localmodel.LocalModelSettingsActivity::class.java)
        }
        bindAiNavigation(view)
        view.onAiAddContentRequested = {
            syncSessionPrivacy()
            if (aiAllowed() && !aiWorkbench.localMode) {
                startActivity(Intent(this, dev.zeroinput.ime.ai.AiComposeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .setAction(dev.zeroinput.ime.ai.AiComposeActivity.ACTION_PICK)
                    .putExtra(Intent.EXTRA_TEXT, ""))
            }
        }
        view.onAiImportContentRequested = ::importAiContent
        view.onAiRemoveAttachment = { index ->
            if (aiAllowed() && index in aiAttachments.indices) {
                aiWorkbench.stop()
                aiAttachments.removeAt(index).bytes.fill(0)
                renderAiContent()
            }
        }
        view.onAiVisibilityChanged = aiVisibility@{ open ->
            if (open) {
                syncSessionPrivacy()
                if (!aiAllowed()) {
                    view.returnToKeyboard()
                    return@aiVisibility
                }
                deviceAgentDraft.close()
                view.setAiDeviceAgentMode(false)
                aiDraft.start(controller?.state?.language ?: InputLanguage.CHINESE, sessionChineseOptions)
                if (activeSession?.controller?.handoffComposition(dev.zeroinput.ai.api.AiLimits.MAX_INPUT_CHARS,
                        aiDraft::appendPreedit) != true) {
                    aiDraft.clear()
                    view.returnToKeyboard()
                    return@aiVisibility
                }
                aiWorkbench.restoreModelMode()
                view.renderLocalModelMode(aiWorkbench.localMode)
                aiWorkbench.refreshModels()
                renderAiContent()
            }
            else {
                deviceAgentDraft.close()
                view.setAiDeviceAgentMode(false)
                aiDraft.close()
                invalidateAiRequest()
            }
            updateScreenCapturePolicy()
        }
    }

    private fun selectAiModelMode(view: ZeroInputView, local: Boolean) {
        syncSessionPrivacy()
        if (!aiAllowed()) return
        if (local && !graph.settings.localAiEnabled) {
            launchActivity(dev.zeroinput.ime.localmodel.LocalModelSettingsActivity::class.java)
            return
        }
        if (aiWorkbench.selectMode(local)) {
            aiNameEditor.reset()
            aiPages.invalidate()
            clearAiAttachments()
            aiDraft.clear()
            view.renderLocalModelMode(local)
            aiWorkbench.refreshModels()
            renderAiContent()
        }
    }

    private fun bindAiNavigation(view: ZeroInputView) {
        view.onAiSettingsRequested = { launchActivity(MainActivity::class.java) }
        view.onAiAssistantRequested = {
            syncSessionPrivacy()
            if (aiAllowed()) {
                invalidateAiRequest()
                launchActivity(dev.zeroinput.ime.ai.AiAssistantActivity::class.java)
            }
        }
        view.onAiDeviceAgentRequested = {
            syncSessionPrivacy()
            if (view.isAiDeviceAgentMode) exitDeviceAgentTaskMode()
            else if (aiAllowed() && !aiWorkbench.localMode) enterDeviceAgentTaskMode()
        }
    }

    private fun bindAiContextView(view: ZeroInputView) {
        view.onAiContextAction = { command ->
            syncSessionPrivacy()
            val accepted = when (command) {
                is dev.zeroinput.ime.ui.AiContextCommand.History -> aiWorkbench.includeHistory(command.revision, command.index, command.included)
                is dev.zeroinput.ime.ui.AiContextCommand.Recent -> aiWorkbench.recentHistory(command.revision)
                is dev.zeroinput.ime.ui.AiContextCommand.Clear -> aiWorkbench.clearContext(command.revision)
                is dev.zeroinput.ime.ui.AiContextCommand.Remove -> aiWorkbench.removeReference(command.revision, command.index)
            }
            if (!accepted) {
                view.renderAiContext(aiWorkbench.contextState)
                if (aiWorkbench.localMode) showAiFeedback(dev.zeroinput.ime.ui.R.string.ai_local_context_rejected)
                else showAiContextRejected()
            }
        }
        view.onAiPageRequested = { syncSessionPrivacy(); if (!aiWorkbench.localMode) aiPages.request() }
        view.onAiPageSelected = aiPages::apply
        view.onAiPageCancelled = aiPages::cancelReview
        view.onAiConversationRename = { id, title ->
            syncSessionPrivacy()
            if (aiAllowed()) { aiPages.cancelReview(); aiNameEditor.start(id, title) }
        }
        view.onAiRenameCancelled = aiNameEditor::cancel
    }

    private fun updateScreenCapturePolicy() {
        window?.window?.let { imeWindow ->
            // Keep protection across panel transitions while private input is enabled.
            if (graph.settings.incognitoMode || graph.settings.privateDraftEnabled || inputView?.isTextStegoOpen == true) {
                imeWindow.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            } else imeWindow.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun handwriting(): HandwritingCoordinator = handwritingCoordinator ?: HandwritingCoordinator(
        handler = mainHandler,
        createRecognizer = { OnnxHandwritingRecognizer(OfflineHandwritingRecognizer(applicationContext, graph.publicResources)) },
        resourceRevision = { graph.publicResources.revision },
        deliver = { result ->
            val view = inputView
            if (view != null && canUseHandwriting(view)) {
                when (result) {
                    is HandwritingResult.Candidates -> view.renderHandwritingCandidates(result.values)
                    HandwritingResult.ResourceUnavailable -> view.renderHandwritingFailure(resourceUnavailable = true)
                    HandwritingResult.Retry -> view.renderHandwritingFailure(resourceUnavailable = false)
                }
            }
        },
    ).also { handwritingCoordinator = it }

    private fun commitHandwriting(value: String): Boolean {
        val view = inputView ?: return false
        if (!inputViewActive || !view.containsHandwritingCandidate(value)) return false
        syncSessionPrivacy()
        val session = activeSession ?: return false
        val connection = session.connectionBinding.resolve(currentInputConnection) ?: return false
        if (!isSessionActive(session, connection) || !view.containsHandwritingCandidate(value)) return false
        handwritingCoordinator?.invalidate()
        modelRanking.invalidate()
        registerInteraction()
        session.controller.reset()
        if (!isSessionActive(session, connection) || view !== inputView || !view.isHandwritingOpen) return false
        val result = editorConnection?.commitPanelTextResult(value) ?: return false
        if (result != CommitTextResult.REJECTED) view.clearHandwriting()
        if (result != CommitTextResult.ACCEPTED) {
            val message = if (result == CommitTextResult.UNKNOWN) dev.zeroinput.ime.ui.R.string.direct_commit_uncertain
                else dev.zeroinput.ime.ui.R.string.direct_commit_rejected
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
        return result == CommitTextResult.ACCEPTED
    }

    private fun canUseShapeLookup(view: ZeroInputView): Boolean =
        view === inputView && view.isShapeLookupOpen && inputViewActive &&
            activeSession?.controller?.state?.privacy?.isSensitive == false

    private fun commitShape(view: ZeroInputView, value: String): Boolean {
        syncSessionPrivacy()
        if (!canUseShapeLookup(view)) return false
        val session = activeSession ?: return false
        val connection = session.connectionBinding.resolve(currentInputConnection) ?: return false
        registerInteraction()
        return isSessionActive(session, connection) &&
            editorConnection?.commitPanelText(value) == true
    }

    private fun boundDraftSession(view: ZeroInputView): InputSession? {
        val session = activeSession ?: return null
        val connection = session.connectionBinding.resolve(currentInputConnection) ?: return null
        return session.takeIf { view === inputView && inputViewActive && isSessionActive(it, connection) && window?.window != null }
    }

    private fun eligibleForPrivateDraft(view: ZeroInputView): Boolean {
        val session = boundDraftSession(view) ?: return false
        val info = currentInputEditorInfo ?: return false
        return dev.zeroinput.ime.input.isPrivateDraftEditor(info, session.controller.state.privacy, configuredPrivacy.incognitoMode)
    }

    private fun eligibleForClipboardImport(view: ZeroInputView): Boolean =
        eligibleForPrivateDraft(view)

    private fun textStegoRestriction(view: ZeroInputView): Int? {
        val session = boundDraftSession(view) ?: return R.string.stego_reselect_editor
        val info = currentInputEditorInfo ?: return R.string.stego_reselect_editor
        val restriction = dev.zeroinput.ime.textstego.stegoEditorRestriction(info, session.controller.state.privacy,
            configuredPrivacy.incognitoMode)
        if (restriction != null) return restriction
        return if (isDeviceUnlocked()) null else R.string.stego_unlock_device
    }

    private fun bindTextStego(view: ZeroInputView) {
        textStego?.close()
        val workspace = dev.zeroinput.ime.textstego.StegoWorkspace({ graph }, mainHandler, view,
            canUse = { textStegoRestriction(view) == null },
            commitTarget = { textStegoCommitTarget(view) },
            notifyUser = { Toast.makeText(this, it, Toast.LENGTH_LONG).show() },
            onSource = { action ->
                if (action == dev.zeroinput.ime.ui.StegoAction.SELECTION) readStegoSelection(view)
                else {
                    val kind = if (action == dev.zeroinput.ime.ui.StegoAction.KEY_FILE)
                        dev.zeroinput.ime.textstego.StegoHandoff.Kind.FILE else dev.zeroinput.ime.textstego.StegoHandoff.Kind.VAULT
                    launchStegoSource(dev.zeroinput.ime.textstego.StegoHandoff.Request(kind, editor = pasteEditorIdentity(),
                        target = when (action) {
                            dev.zeroinput.ime.ui.StegoAction.VAULT_COVER -> dev.zeroinput.ime.ui.StegoField.COVER
                            dev.zeroinput.ime.ui.StegoAction.VAULT_SECRET -> dev.zeroinput.ime.ui.StegoField.SECRET
                            else -> dev.zeroinput.ime.ui.StegoField.CARRIER
                        },
                        carrier = if (action == dev.zeroinput.ime.ui.StegoAction.VAULT_COVER) workspaceDetachedCarrier() else null,
                        wording = textStego?.wordingProfile,
                        fileUse = if (kind == dev.zeroinput.ime.textstego.StegoHandoff.Kind.FILE) textStego?.wordingFileUse() else null))
                }
            }, onSave = { value -> launchStegoSource(dev.zeroinput.ime.textstego.StegoHandoff.Request(
                dev.zeroinput.ime.textstego.StegoHandoff.Kind.SAVE, value)) },
            openLocalNote = { carrier -> launchStegoSource(dev.zeroinput.ime.textstego.StegoHandoff.Request(
                dev.zeroinput.ime.textstego.StegoHandoff.Kind.LOCAL_NOTE, carrier)) })
        textStego = workspace
        view.onTextStegoRequested = {
            syncSessionPrivacy()
            val restriction = textStegoRestriction(view)
            if (restriction == null) {
                registerInteraction(preserveStegoPaste = true)
                view.openTextStego()
            } else Toast.makeText(this, restriction, Toast.LENGTH_SHORT).show()
        }
        view.onTextStegoVisibilityChanged = { visible ->
            updateScreenCapturePolicy()
            if (visible) {
                // An empty composition must not replace the user's selected carrier.
                // reset() clears an editor composing span through setComposingText.
                if (controller?.state?.snapshot?.isComposing == true) controller?.reset()
                val file = graph.stegoHandoff.takeFile(pasteEditorIdentity())
                val paste = graph.stegoHandoff.takePaste(pasteEditorIdentity())
                try {
                    val carrier = paste?.let { if (it.target == dev.zeroinput.ime.ui.StegoField.CARRIER) it.text else it.carrier }?.let(::String)
                    workspace.open(controller?.state?.language ?: InputLanguage.CHINESE, sessionChineseOptions, carrier, file?.factor,
                        wording = paste?.wording, fileUse = file?.use)
                    if (paste != null && paste.target != dev.zeroinput.ime.ui.StegoField.CARRIER)
                        paste.text?.let { workspace.pasteText(paste.target, String(it)) }
                } finally { file?.close(); paste?.close() }
            } else workspace.close()
        }
    }

    private fun workspaceDetachedCarrier(): CharArray? = textStego?.detachedCarrierForPaste()

    private fun textStegoCommitTarget(view: ZeroInputView): ((String) -> Boolean)? {
        if (!view.isTextStegoOpen || textStegoRestriction(view) != null) return null
        val session = activeSession ?: return null
        val connection = session.connectionBinding.resolve(currentInputConnection) ?: return null
        val interaction = interactionSequence
        return { value -> view.isTextStegoOpen && textStegoRestriction(view) == null &&
            interaction == interactionSequence && isSessionActive(session, connection) &&
            editorConnection?.commitPanelText(value) == true }
    }

    private fun readStegoSelection(view: ZeroInputView) {
        if (!view.isTextStegoOpen || textStegoRestriction(view) != null) return
        val workspace = textStego ?: return
        val authorized = workspace.selectionAuthorization() ?: return
        val session = activeSession ?: return
        val connection = session.connectionBinding.resolve(currentInputConnection) ?: return
        val interaction = interactionSequence
        val length = editorConnection?.selectedLength() ?: 0
        selectionReader.read(length, { connection.getSelectedText(0) }, {
            view === inputView && view.isTextStegoOpen && isSessionActive(session, connection) &&
                interactionSequence == interaction && textStegoRestriction(view) == null &&
                editorConnection?.selectedLength() == length && textStego === workspace && authorized()
        }, naturalWording = workspace.acceptsUnmarkedCarrier) { draft ->
            val chars = draft?.takeForStego()
            if (chars == null) Toast.makeText(this, R.string.stego_import_selection_failed, Toast.LENGTH_SHORT).show()
            else try { workspace.importCarrier(String(chars)) } finally { chars.fill('\u0000') }
        }
    }

    private fun launchStegoSource(request: dev.zeroinput.ime.textstego.StegoHandoff.Request) {
        val token = graph.stegoHandoff.put(request)
        inputView?.closeAuxiliaryInput()
        try {
            startActivity(Intent(this, dev.zeroinput.ime.textstego.StegoSourceActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(dev.zeroinput.ime.textstego.StegoSourceActivity.EXTRA_TOKEN, token))
        } catch (_: RuntimeException) {
            graph.stegoHandoff.discard(token)
            Toast.makeText(this, R.string.stego_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun isDeviceUnlocked(): Boolean =
        dev.zeroinput.ime.input.isPrivateDraftDeviceAvailable(this)

    private fun canUsePrivateDraft(view: ZeroInputView): Boolean =
        view.isPrivateDraftOpen && graph.settings.privateDraftEnabled && eligibleForPrivateDraft(view)

    private fun openDefaultPrivateDraft() {
        val view = inputView ?: return
        if (graph.settings.privateDraftEnabled && !graph.securePaste.inProgress && !graph.stegoHandoff.hasPaste() &&
            !view.isPrivateDraftOpen && !view.isSecureClipboardOpen &&
            eligibleForPrivateDraft(view) && isDeviceUnlocked()) {
            updateScreenCapturePolicy()
            view.openPrivateDraft()
        }
    }

    private fun requestPrivateDraft(view: ZeroInputView, enabled: Boolean) {
        syncSessionPrivacy()
        if (view !== inputView || privateDraftToggle != null || clipboardGuide.isShowing) return
        if (!eligibleForPrivateDraft(view) || !isDeviceUnlocked()) {
            Toast.makeText(this, R.string.private_draft_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        registerInteraction()
        if (enabled && graph.settings.privateDraftEnabled) {
            openDefaultPrivateDraft()
            return
        }
        if (enabled == graph.settings.privateDraftEnabled) return
        if (enabled && !graph.settings.secureClipboardEnabled) {
            val session = activeSession
            val interaction = interactionSequence
            clipboardGuide.show(view, attachedToIme = true) {
                if (activeSession === session && interaction == interactionSequence && eligibleForPrivateDraft(view) &&
                    isDeviceUnlocked() && !graph.settings.privateDraftEnabled) authenticatePrivateDraft(true)
            }
        } else authenticatePrivateDraft(enabled)
    }

    private fun authenticatePrivateDraft(enabled: Boolean) {
        val title = if (enabled) R.string.private_draft_enable else R.string.private_draft_disable
        privateDraftToggle = dev.zeroinput.ime.auth.AuthenticationBroker.requestCancellable(this, title) { grant ->
            if (privateDraftToggle == null) return@requestCancellable
            privateDraftToggle = null
            if (grant != null && isDeviceUnlocked()) graph.settings.setPrivateDraftEnabled(enabled, grant)
            else Toast.makeText(this, R.string.authentication_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun privateDraftCommitTarget(view: ZeroInputView): ((String) -> Boolean)? {
        val session = activeSession ?: return null
        val connection = session.connectionBinding.resolve(currentInputConnection) ?: return null
        if (!canUsePrivateDraft(view) || !isDeviceUnlocked()) return null
        val interaction = interactionSequence
        return { value ->
            canUsePrivateDraft(view) && isDeviceUnlocked() && interaction == interactionSequence && isSessionActive(session, connection) &&
                editorConnection?.commitPanelText(value) == true
        }
    }

    private fun aiAllowed(): Boolean {
        val session = activeSession ?: return false
        val connection = session.connectionBinding.resolve(currentInputConnection) ?: return false
        return inputViewActive && inputView?.isAiOpen == true && isSessionActive(session, connection) &&
            dev.zeroinput.ime.ai.AiEditorPolicy.allows(session.controller.state.privacy)
    }

    private fun submitAiRequest(action: AiAction, @Suppress("UNUSED_PARAMETER") input: String, targetLanguage: String?) {
        syncSessionPrivacy()
        if (!aiAllowed()) return
        if (aiNameEditor.active) { aiNameEditor.save(); return }
        if (!aiPages.ensureCurrent()) return
        aiPages.cancelReview()
        val submitted = aiDraft.submittedText()?.trim() ?: return
        aiWorkbench.submit(action, submitted, targetLanguage, aiAttachments)
    }

    private fun enterDeviceAgentTaskMode() {
        val target = currentInputEditorInfo?.packageName?.takeIf { it.isNotBlank() }
        if (target == null || target == packageName) {
            showAiFeedback(dev.zeroinput.ime.R.string.ai_device_agent_not_authorized)
            return
        }
        val policy = graph.deviceAgentPolicySnapshot()
        if (!policy.enabled || !policy.disclosureAccepted) {
            launchActivity(dev.zeroinput.ime.ai.device.DeviceAgentSettingsActivity::class.java)
            return
        }
        aiWorkbench.stop()
        // Retire both the visible draft and any question held while editing a title.
        aiNameEditor.reset()
        aiDraft.close()
        deviceAgentDraft.start(controller?.state?.language ?: InputLanguage.CHINESE, sessionChineseOptions)
        inputView?.setAiDeviceAgentMode(true)
    }

    private fun exitDeviceAgentTaskMode() {
        cancelDeviceAgentTask()
        deviceAgentDraft.close()
        inputView?.setAiDeviceAgentMode(false)
        if (inputView?.isAiOpen == true && aiAllowed()) {
            aiDraft.start(controller?.state?.language ?: InputLanguage.CHINESE, sessionChineseOptions)
        }
    }

    private fun startDeviceAgentTask(@Suppress("UNUSED_PARAMETER") submittedByView: String) {
        syncSessionPrivacy()
        if (!aiAllowed()) return
        // A second tap must not replace the live handle with a rejected no-op:
        // that would make onFinishInputView unable to cancel the running task.
        if (graph.deviceAgentCoordinator.hasActiveTask || deviceAgentRequestHandle != null) {
            showAiFeedback(dev.zeroinput.ime.R.string.ai_device_agent_task_busy)
            return
        }
        val value = deviceAgentDraft.submittedText()?.trim() ?: return
        if (value.isBlank()) {
            showAiFeedback(dev.zeroinput.ime.R.string.ai_device_agent_task_hint)
            return
        }
        val target = currentInputEditorInfo?.packageName?.takeIf { it.isNotBlank() }
        if (target == null || target == packageName) {
            showAiFeedback(dev.zeroinput.ime.R.string.ai_device_agent_not_authorized)
            return
        }
        val policy = graph.deviceAgentPolicySnapshot()
        if (!policy.enabled || !policy.disclosureAccepted) {
            launchActivity(dev.zeroinput.ime.ai.device.DeviceAgentSettingsActivity::class.java)
            return
        }
        // The keyboard task surface has no separate screenshot confirmation;
        // keep its request strictly structural. The standalone task activity
        // provides the explicit per-task screenshot opt-in.
        deviceAgentRequestHandle = graph.deviceAgentCoordinator.start(value, target, policy.copy(allowScreenshots = false)) { event ->
            when (event) {
                is dev.zeroinput.ai.api.DeviceAgentEvent.Completed -> finishDeviceAgentUi(
                    dev.zeroinput.ime.R.string.ai_device_agent_task_completed, event.message,
                )
                is dev.zeroinput.ai.api.DeviceAgentEvent.Failed -> finishDeviceAgentUi(
                    dev.zeroinput.ime.R.string.ai_device_agent_task_failed, event.message,
                )
                is dev.zeroinput.ai.api.DeviceAgentEvent.State ->
                    if (event.state == dev.zeroinput.ai.api.DeviceAgentState.PAUSED) {
                        finishDeviceAgentUi(
                            dev.zeroinput.ime.R.string.ai_device_agent_task_failed, event.message,
                        )
                    }
                else -> Unit
            }
        }
        showAiFeedback(dev.zeroinput.ime.R.string.ai_device_agent_task_started)
    }

    private fun finishDeviceAgentUi(message: Int, detail: String) {
        deviceAgentRequestHandle = null
        android.widget.Toast.makeText(this, getString(message, detail), android.widget.Toast.LENGTH_LONG).show()
        exitDeviceAgentTaskMode()
    }

    private fun cancelDeviceAgentTask() {
        val handle = deviceAgentRequestHandle
        deviceAgentRequestHandle = null
        handle?.cancel()
    }

    private fun useSelectedAiDraftText(source: String, start: Int, end: Int) {
        syncSessionPrivacy()
        if (!aiAllowed() || aiNameEditor.active || !aiPages.ensureCurrent()) return
        val committed = aiDraft.committedText()
        val selected = dev.zeroinput.ime.ai.validatedAiDraftSelection(source, committed, start, end)
        if (selected == null) {
            showAiContextRejected()
            return
        }
        aiPages.cancelReview()
        aiWorkbench.stop()
        if (!aiDraft.replaceCommittedText(selected)) showAiContextRejected()
    }

    private fun renderAiContent() {
        inputView?.renderAiImportedContent(!aiWorkbench.localMode && graph.aiContentInbox.available(), aiAttachments.map { it.displayName })
    }

    private fun importAiContent() {
        syncSessionPrivacy()
        if (!aiAllowed() || aiWorkbench.localMode) return
        val accepted = graph.aiContentInbox.claimIfAccepted { content -> acceptAiContent(content) }
        if (accepted == false) showAiContextRejected()
        renderAiContent()
    }

    private fun acceptAiContent(content: dev.zeroinput.ime.ai.AiImportedContent): Boolean {
        val references = runCatching { dev.zeroinput.ime.ai.importedReferences(String(content.text)) }.getOrNull()
        val attachmentsFit = aiAttachments.size + content.attachments.size <= dev.zeroinput.ai.api.AiLimits.MAX_ATTACHMENTS &&
            aiAttachments.sumOf { it.bytes.size } + content.attachments.sumOf { it.bytes.size } <=
            dev.zeroinput.ai.api.AiLimits.MAX_ATTACHMENT_BYTES
        if (references != null && attachmentsFit && aiWorkbench.addReferences(aiWorkbench.contextState.revision, references)) {
            aiAttachments.addAll(content.attachments)
            content.text.fill('\u0000')
            return true
        }
        return false
    }

    private fun cancelAiRequest() {
        aiWorkbench.cancelRequest()
        if (aiPageBinding.isInitialized()) aiPages.invalidate()
    }

    private fun invalidateAiRequest(keepLocalPanel: Boolean = false) {
        aiNameEditor.reset()
        if (aiPageBinding.isInitialized()) aiPages.invalidate()
        clearAiAttachments()
        aiWorkbench.invalidate()
        inputView?.clearAiSession(keepLocalPanel)
        aiDraft.close()
        deviceAgentDraft.close()
        if (keepLocalPanel && aiAllowed()) {
            aiDraft.start(controller?.state?.language ?: InputLanguage.CHINESE, sessionChineseOptions)
            // clearAiSession reset the rows after invalidate published the new local revision.
            inputView?.renderAiContext(aiWorkbench.contextState)
            aiWorkbench.refreshModels()
        }
    }

    private fun clearAiAttachments() {
        aiAttachments.forEach { it.bytes.fill(0) }
        aiAttachments.clear()
        renderAiContent()
    }

    private fun insertAiResult(displayedResult: String, includeThinking: Boolean, sections: List<Int>?) {
        syncSessionPrivacy()
        val session = activeSession ?: return
        val connection = session.connectionBinding.resolve(currentInputConnection)
        if (connection == null) {
            aiWorkbench.invalidate()
            inputView?.returnToKeyboard()
            return
        }
        if (!aiAllowed() || !aiPages.ensureCurrent() || !isSessionActive(session, connection)) return
        val inserted = aiWorkbench.consumeResult(includeThinking, displayedResult, sections, prepareCommit = {
            registerInteraction()
            session.controller.reset()
        }) { text ->
            isSessionActive(session, connection) && editorConnection?.commitPanelText(text) == true
        }
        if (activeSession !== session || inputView?.isAiOpen != true) return
        if (inserted != null) inputView?.returnToKeyboard()
        else android.widget.Toast.makeText(this, dev.zeroinput.ime.ui.R.string.ai_insert_unconfirmed,
            android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun handleKeyboardAction(action: KeyboardAction) {
        if (inputView?.isTextStegoOpen == true) { textStego?.type(action); return }
        if (inputView?.isPrivateDraftOpen == true) {
            privateDraft.type(action)
            return
        }
        if (inputView?.isShapeLookupOpen == true) {
            shapeLookup.type(action)
            return
        }
        if (inputView?.isHandwritingOpen == true) inputView?.clearHandwriting()
        registerInteraction(preserveWordAssociations = true)
        syncSessionPrivacy()
        maybeReloadLanguagePack()
        if (action is KeyboardAction.Text || action == KeyboardAction.Backspace) modelRanking.typing()
        else if (action != KeyboardAction.Space && action != KeyboardAction.Enter) modelRanking.invalidate()
        if (configuredHapticFeedback) {
            inputView?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        when (action) {
            is KeyboardAction.MoveDraftCaret -> Unit
            is KeyboardAction.Text -> controller?.handle(InputCommand.Text(action.value))
            is KeyboardAction.LiteralText -> controller?.handle(InputCommand.LiteralText(action.value))
            is KeyboardAction.PairedText -> controller?.handle(InputCommand.PairedText(action.opening, action.closing))
            KeyboardAction.Backspace -> controller?.handle(InputCommand.Backspace)
            KeyboardAction.InsertPinyinSeparator -> controller?.handle(InputCommand.InsertPinyinSeparator)
            KeyboardAction.SelectSyllable -> controller?.handle(InputCommand.SelectSyllable)
            KeyboardAction.Space -> controller?.handle(InputCommand.Space)
            KeyboardAction.Enter -> controller?.handle(InputCommand.Enter)
            KeyboardAction.SwitchLanguage -> {
                controller?.switchLanguage()
                controller?.state?.language?.let {
                    graph.settings.selectBuiltInLanguage(it)
                    refreshConfiguredSettings()
                    selectSystemSubtype(it)
                }
            }
            KeyboardAction.OpenSettings -> launchActivity(MainActivity::class.java)
            KeyboardAction.ShowSecureClipboard -> Unit
            KeyboardAction.ShowEmoji -> Unit
            KeyboardAction.Shift,
            KeyboardAction.ShowLetters,
            KeyboardAction.ShowSymbols,
            KeyboardAction.ShowNumbers,
            KeyboardAction.ShowMoreSymbols,
            KeyboardAction.ShowPreviousSymbols,
            KeyboardAction.ShowSymbolGroups,
            -> Unit
        }
        retryEngineWarmupIfIdle()
    }

    private fun handleControllerCommand(command: InputCommand) {
        if (inputView?.isTextStegoOpen == true) { textStego?.command(command); return }
        if (inputView?.isPrivateDraftOpen == true) {
            privateDraft.command(command)
            return
        }
        if (inputView?.isShapeLookupOpen == true) return
        if (inputView?.isSearchEditing == true) {
            registerInteraction()
            syncSessionPrivacy()
            if (searchInputAvailable()) searchDraft.command(command)
            return
        }
        if (inputView?.isAiOpen == true) {
            syncSessionPrivacy()
            if (aiAllowed()) { aiWorkbench.stop(); aiDraft.command(command) }
            return
        }
        if (command == InputCommand.ReconvertLast || command == InputCommand.UndoSelection ||
            command is InputCommand.SelectReading || command == InputCommand.SelectSyllable ||
            command == InputCommand.InsertPinyinSeparator || command is InputCommand.SelectComposition) modelRanking.invalidate()
        registerInteraction(preserveReconversion = command == InputCommand.ReconvertLast, preserveWordAssociations = true)
        syncSessionPrivacy()
        maybeReloadLanguagePack()
        controller?.handle(command)
        retryEngineWarmupIfIdle()
    }

    private fun retryEngineWarmupIfIdle() {
        val session = activeSession ?: return
        if (session.controller.state.snapshot.isComposing) return
        if (languagePackReloadPending &&
            (session.controller.state.language != configuredLanguage ||
                session.controller.state.languagePackKey != configuredLanguagePackKey)
        ) maybeReloadLanguagePack()
        if (engineWarmupRetry) {
            engineWarmupRetry = false
            scheduleEngineWarmup(session, force = true)
        }
    }

    @Suppress("DEPRECATION")
    private fun selectSystemSubtype(language: InputLanguage) {
        val manager = getSystemService(InputMethodManager::class.java) ?: return
        val method = manager.inputMethodList.firstOrNull {
            it.packageName == packageName && it.serviceName == ZeroInputService::class.java.name
        } ?: return
        val subtype = (0 until method.subtypeCount).asSequence()
            .map(method::getSubtypeAt)
            .firstOrNull { languageForSubtype(it) == language }
            ?: return
        // Keep Android's selection in sync so a new editor or configuration
        // change restores the language chosen on the keyboard.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            switchInputMethod(method.id, subtype)
        } else {
            val token = window?.window?.attributes?.token ?: return
            manager.setInputMethodAndSubtype(token, method.id, subtype)
        }
    }

    private fun commitEmoji(entry: EmojiEntry) {
        modelRanking.invalidate()
        registerInteraction()
        syncSessionPrivacy()
        val session = activeSession ?: return
        val connection = currentInputConnection ?: return
        val boundConnection = session.connectionBinding.resolve(connection) ?: return
        if (!isSessionActive(session, boundConnection)) return
        val personalizationAllowed = session.controller.state.privacy.personalizationAllowed
        if (!expressionIsCurrent(entry, personalizationAllowed)) return
        val value = entry.value
        val emojiRevision = graph.emojiHistory.currentRevision()
        val writeGeneration = personalizationWriteGeneration.get()
        session.controller.reset()
        if (!isSessionActive(session, boundConnection)) return
        if (editorConnection?.commitPanelText(value) != true) return
        if (personalizationAllowed) {
            // Recording history is encrypted I/O and must not delay the key
            // event that just committed the emoji.
            runCatching {
                BoundedExecutors.purge(localDataExecutor)
                localDataExecutor.execute {
                    if (personalizationWriteGeneration.get() == writeGeneration) {
                        runCatching { graph.emojiHistory.recordIfRevision(value, emojiRevision) {
                            personalizationWriteGeneration.get() == writeGeneration
                        } }
                    }
                    mainHandler.post {
                        if (activeSession === session &&
                            personalizationWriteGeneration.get() == writeGeneration &&
                            inputView != null
                        ) {
                            inputView?.let(::renderLocalPanels)
                        }
                    }
                }
            }
        }
        inputView?.let(::renderLocalPanels)
    }

    private fun syncSessionPrivacy() {
        val session = activeSession ?: return
        if (session.controller.updatePrivacy(configuredPrivacy)) {
            inputView?.clearExpressionSession()
            handwritingCoordinator?.invalidate()
            inputView?.clearHandwriting()
            invalidateAiRequest()
            inputView?.cancelPendingGestures()
            inputView?.configureSoundEffects(configuredSoundEffects)
            inputView?.configurePairedSymbols(configuredPairedSymbols)
            // A prepared engine carries the old policy. Invalidate it before
            // publishing the new state, then let the worker build a context
            // that matches the tightened policy.
            cancelEngineWarmup(clearInstalled = true)
            invalidatePendingPersonalization()
            // A policy change can happen while the authentication activity is
            // in the foreground.  Invalidate any grant started under the old
            // policy before publishing the new session state.
            registerInteraction()
            inputView?.let(::renderLocalPanels)
            scheduleEngineWarmup(session, force = true)
        }
    }

    private fun expressionIsCurrent(entry: EmojiEntry, allowed: Boolean): Boolean = if (entry.customId == null) {
        EmojiCatalog.find(entry.value) == entry
    } else {
        allowed && personalExpressionRevision == graph.expressions.revision() && entry in personalExpressionCache.custom
    }

    private fun setExpressionFavorite(entry: EmojiEntry, selected: Boolean) {
        registerInteraction()
        syncSessionPrivacy()
        val session = activeSession ?: return
        if (!session.controller.state.privacy.personalizationAllowed || !expressionIsCurrent(entry, true)) return
        val generation = personalizationWriteGeneration.get()
        val deletion = graph.expressions.generation()
        val contentRevision = graph.expressions.revision()
        val current = { personalizationWriteGeneration.get() == generation &&
            activeSession === session && (entry.customId == null || contentRevision == graph.expressions.revision()) }
        runCatching {
            localDataExecutor.execute {
                val result = runCatching { graph.expressions.favorite(entry.value, selected, deletion, current) }
                if (result.isSuccess) graph.notifyExpressionsChanged()
                mainHandler.post {
                    if (personalizationWriteGeneration.get() != generation || activeSession !== session) return@post
                    if (result.isFailure) Toast.makeText(this, R.string.expression_operation_failed, Toast.LENGTH_SHORT).show()
                    inputView?.let(::renderLocalPanels)
                }
            }
        }.onFailure { Toast.makeText(this, R.string.expression_operation_failed, Toast.LENGTH_SHORT).show() }
    }

    private fun unlockAndCommitSecureItem(id: String) {
        modelRanking.invalidate()
        registerInteraction()
        syncSessionPrivacy()
        if (!graph.settings.secureClipboardEnabled) {
            launchActivity(SecureClipboardManagerActivity::class.java)
            return
        }
        val session = activeSession ?: return
        if (session.controller.state.privacy.isSensitive) return
        val connection = currentInputConnection ?: return
        val boundConnection = session.connectionBinding.resolve(connection) ?: return
        if (!isSessionActive(session, boundConnection)) return
        val source = pasteEditorIdentity() ?: return
        graph.securePaste.request(id, source)
    }

    private fun bindPasteConsent(authenticationFinished: Boolean = false) {
        if (!inputViewActive) return
        val session = activeSession ?: return
        val identity = pasteEditorIdentity()
        // The OS credential screen may itself start a temporary sensitive editor.
        // It never receives a grant or a paste control; bind only after return.
        if (graph.securePaste.deferBinding(identity, authenticationFinished)) return
        if (identity == null || session.controller.state.privacy.isSensitive) cancelPasteConsent()
        else inputView?.renderPasteConfirmation(graph.securePaste.bind(session.token, identity))
    }

    private fun pasteEditorIdentity(info: EditorInfo? = currentInputEditorInfo): dev.zeroinput.ime.clipboard.PasteEditorIdentity? =
        info?.let { it.packageName?.let { name ->
            dev.zeroinput.ime.clipboard.PasteEditorIdentity(name, it.fieldId, it.inputType)
        } }

    private fun confirmSecurePaste() {
        syncSessionPrivacy()
        val session = activeSession ?: return
        val connection = session.connectionBinding.resolve(currentInputConnection) ?: return
        val identity = pasteEditorIdentity() ?: return
        if (!inputViewActive || session.controller.state.privacy.isSensitive) { cancelPasteConsent(); return }
        val consent = graph.securePaste.confirm(session.token, identity) ?: return
        val grant = consent.grant
        val id = consent.id
        val generation = consent.generation
        registerInteraction()
        val request = SecureClipboardRequest(id, session, connection, interactionSequence)
        secureClipboardRequest = request
        try {
            request.task = secureClipboardExecutor.submit {
                if (secureClipboardRequest !== request || !isSessionActive(session, connection) ||
                    !graph.settings.secureClipboardEnabled || generation != graph.secureClipboard.captureGeneration()) return@submit
                val result = runCatching {
                    graph.secureClipboard.read(id, grant, generation) {
                        secureClipboardRequest === request && isSessionActive(session, connection)
                    }
                }
                mainHandler.post {
                    if (secureClipboardRequest !== request) return@post
                    secureClipboardRequest = null
                    if (!isSessionActive(session, connection) || interactionSequence != request.interaction ||
                        !graph.settings.secureClipboardEnabled || generation != graph.secureClipboard.captureGeneration()) return@post
                    val value = result.getOrNull()
                    if (value == null) Toast.makeText(this, R.string.operation_failed, Toast.LENGTH_SHORT).show()
                    else {
                        session.controller.reset()
                        if (!isSessionActive(session, connection)) return@post
                        if (editorConnection?.commitPanelText(value) == true) inputView?.returnToKeyboard()
                        else Toast.makeText(this, R.string.operation_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { clearSecureClipboardRequest(request) }
    }

    private fun cancelPasteConsent() {
        graph.securePaste.cancel()
        inputView?.renderPasteConfirmation(false)
    }

    private fun copySelectedText() {
        registerInteraction()
        syncSessionPrivacy()
        val session = activeSession ?: return
        if (!inputViewActive || session.controller.state.privacy.isSensitive) return
        val connection = session.connectionBinding.resolve(currentInputConnection) ?: return
        val length = editorConnection?.selectedLength() ?: 0
        val source = pasteEditorIdentity() ?: return
        val interaction = interactionSequence
        val generation = graph.secureClipboard.captureGeneration()
        val settingsGeneration = personalizationWriteGeneration.get()
        selectionReader.read(length, { connection.getSelectedText(0) }, {
            inputViewActive && isSessionActive(session, connection) && interactionSequence == interaction &&
                personalizationWriteGeneration.get() == settingsGeneration &&
                !session.controller.state.privacy.isSensitive && editorConnection?.selectedLength() == length
        }) { draft ->
            if (draft == null) {
                Toast.makeText(this, R.string.clipboard_selection_unavailable, Toast.LENGTH_SHORT).show()
            } else {
                clipboardCopy.offer(draft, generation, source, session.token, graph.settings.secureClipboardEnabled)
                graph.clipboardGuard.protectAfterPrivateCopy { activeSession === session }
            }
        }
    }

    private fun bindCopyConfirmation() {
        if (!clipboardCopy.awaitingReturn) return
        val session = activeSession ?: return
        val source = pasteEditorIdentity() ?: return
        if (inputViewActive && !session.controller.state.privacy.isSensitive &&
            session.connectionBinding.resolve(currentInputConnection) != null) {
            clipboardCopy.bindReturnedEditor(session.token, source)
        }
    }

    private fun actOnCopyConfirmation() {
        syncSessionPrivacy()
        val session = activeSession ?: return
        val source = pasteEditorIdentity() ?: return
        if (!inputViewActive || session.controller.state.privacy.isSensitive ||
            session.connectionBinding.resolve(currentInputConnection) == null) {
            clipboardCopy.cancel()
            return
        }
        if (clipboardCopy.reviewEnablesVault) {
            val view = inputView ?: return
            clipboardGuide.show(view, attachedToIme = true) {
                if (inputViewActive && activeSession === session && isDeviceUnlocked() &&
                    view === inputView && !session.controller.state.privacy.isSensitive &&
                    session.connectionBinding.resolve(currentInputConnection) != null && pasteEditorIdentity() == source) {
                    clipboardCopy.act(session.token, source)
                }
            }
        } else clipboardCopy.act(session.token, source)
    }


    private fun renderLocalPanels(view: ZeroInputView) {
        view.setAiThinkingVisible(graph.settings.aiThinkingVisible)
        renderDictationAvailability(view)
        val session = activeSession
        val personalizationAllowed = inputViewActive && session?.controller?.state?.privacy?.personalizationAllowed == true
        view.renderImportAvailable(graph.clipboardGuardPreferences.options.foregroundImport && eligibleForClipboardImport(view))
        view.renderCopySelectionAvailable(inputViewActive && session?.controller?.state?.privacy?.isSensitive == false)
        if (!personalizationAllowed) recentEmojiCache = emptyList()
        if (!personalizationAllowed || personalExpressionRevision != graph.expressions.revision()) {
            personalExpressionCache = PersonalExpressionsUi()
        }
        view.renderExpressions(personalizationAllowed, personalExpressionCache, if (personalizationAllowed) recentEmojiCache else emptyList())
        scheduleLocalPanelRefresh(personalizationAllowed)
        refreshClipboardIndex(view)
    }

    private fun localDictationAllowed(): Boolean {
        val editor = currentInputEditorInfo ?: return false
        return graph.settings.localDictationEnabled && graph.localModels.isInstalled(LocalModelCatalog.DICTATION_ID) &&
            inputViewActive && editorPrivacy.allowsLocalDictation(editor, graph.settings.privacyConfiguration())
    }

    private fun renderDictationAvailability(view: ZeroInputView) {
        val allowed = localDictationAllowed()
        if (!allowed) cancelLocalDictation()
        view.renderDictationAvailability(allowed)
    }

    private fun beginLocalDictation() {
        val session = activeSession ?: return
        val connection = session.connectionBinding.resolve(currentInputConnection) ?: return
        if (!localDictationAllowed() || inputView?.dictationSurfaceAvailable != true || !isDeviceUnlocked() ||
            !isSessionActive(session, connection)) return
        registerInteraction()
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            launchActivity(DictationPermissionActivity::class.java)
            return
        }
        val interaction = interactionSequence
        fun current() = interactionSequence == interaction && isSessionActive(session, connection) && isDeviceUnlocked() &&
            localDictationAllowed() && inputView?.dictationSurfaceAvailable == true &&
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        dictation.begin(::current) { text ->
            if (!current()) return@begin false
            registerInteraction()
            session.controller.reset()
            isSessionActive(session, connection) && editorConnection?.commitPanelText(text) == true
        }
    }

    private fun renderDictation(state: LocalImeDictation.State, seconds: Int) {
        inputView?.renderDictationProgress(seconds.takeIf { state == LocalImeDictation.State.RECORDING },
            transcribing = state == LocalImeDictation.State.TRANSCRIBING,
            preparing = state == LocalImeDictation.State.PREPARING,
            loading = state == LocalImeDictation.State.LOADING)
        when (state) {
            LocalImeDictation.State.NO_SPEECH -> showAiFeedback(R.string.local_dictation_no_speech)
            LocalImeDictation.State.TOO_LONG -> showAiFeedback(R.string.local_dictation_timed_out)
            LocalImeDictation.State.BUSY -> showAiFeedback(R.string.local_dictation_busy)
            LocalImeDictation.State.UNAVAILABLE -> showAiFeedback(R.string.local_dictation_unavailable)
            LocalImeDictation.State.LOW_MEMORY -> showAiFeedback(R.string.local_dictation_low_memory)
            else -> Unit
        }
    }

    private fun cancelLocalDictation() { if (dictationDelegate.isInitialized()) dictation.cancel() }

    private fun refreshClipboardIndex(view: ZeroInputView, retry: Boolean = false) {
        val session = activeSession
        clipboardIndex.refresh(retry) {
            inputView === view && inputViewActive && session != null && activeSession === session &&
                session.connectionBinding.resolve(currentInputConnection) != null &&
                !session.controller.state.privacy.isSensitive && graph.settings.secureClipboardEnabled &&
                getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == false
        }
    }

    private fun scheduleLocalPanelRefresh(personalizationAllowed: Boolean) {
        val revision = ++localPanelRevision
        val session = activeSession
        val generation = personalizationWriteGeneration.get()
        val deletion = graph.expressions.generation()
        val current = { revision == localPanelRevision && activeSession === session &&
            generation == personalizationWriteGeneration.get() }
        localPanelTask?.cancel(false)
        BoundedExecutors.purge(localDataExecutor)
        localPanelTask = runCatching {
            localDataExecutor.submit {
                if (!current()) return@submit
                val personal = if (personalizationAllowed) {
                    runCatching { graph.expressions.snapshot(deletion, current) }.getOrNull()
                } else null
                val recent = if (personalizationAllowed && current()) {
                    runCatching { graph.emojiHistory.recent(isCurrent = current) }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
                mainHandler.post {
                    if (!current() || inputView == null) return@post
                    val currentPersonalizationAllowed =
                        inputViewActive && activeSession?.controller?.state?.privacy?.personalizationAllowed == true
                    // Do not retain personal panel data in memory after the
                    // session has become private/disabled, even if the worker
                    // completed a read that started under the old policy.
                    recentEmojiCache = if (currentPersonalizationAllowed) recent else emptyList()
                    personalExpressionRevision = personal?.revision ?: -1L
                    personalExpressionCache = if (currentPersonalizationAllowed && personal != null &&
                        personal.revision == graph.expressions.revision()) personal.data.presentation() else PersonalExpressionsUi()
                    inputView?.renderExpressions(currentPersonalizationAllowed, personalExpressionCache, recentEmojiCache)
                }
            }
        }.getOrNull()
        if (localPanelTask == null && current()) {
            Toast.makeText(this, R.string.operation_failed, Toast.LENGTH_SHORT).show()
            recentEmojiCache = emptyList()
            personalExpressionCache = PersonalExpressionsUi()
            personalExpressionRevision = -1L
            inputView?.renderExpressions(personalizationAllowed, personalExpressionCache, emptyList())
        }
    }

    private fun scheduleEngineWarmup(session: InputSession, force: Boolean = false) {
        if (activeSession !== session ||
            (!hardwareEngineDemand && (!inputViewActive || pendingVisibleWarmup != null))) return
        reconcileChineseOptions()
        if (!session.controller.state.privacy.suggestionsAllowed) {
            cancelEngineWarmup(clearInstalled = true)
            return
        }
        if (session.controller.state.engineDescriptor != null &&
            session.matchesWarmup(installedEngineWarmupContext, sessionChineseOptions, nativeRetryRequested)) return
        if (!force && session.matchesWarmup(unavailableEngineWarmupContext, sessionChineseOptions, nativeRetryRequested)) return
        if (engineWarmupInFlight && session.matchesWarmup(engineWarmupContext, sessionChineseOptions, nativeRetryRequested)) return
        val request = session.warmupRequest(sessionChineseOptions, nativeRetryRequested)

        if (nativeRetryRequested && graph.rime.runtime.state == RimeRuntimeState.FAILED) {
            session.controller.reloadEngineIfIdle()
        }

        unavailableEngineWarmupContext = null
        engineWarmupRetry = false
        engineWarmupContext = request
        engineWarmupInFlight = true
        graph.requestNativeWarmup(request)
        val ticket = engineWarmupCoordinator?.request(request)
        if (ticket == null) {
            engineWarmupInFlight = false
            unavailableEngineWarmupContext = request
        } else {
            engineWarmupTicket = ticket
        }
        renderEngineStatus()
    }

    private fun handleEngineWarmupResult(result: EngineWarmupResult) {
        val currentRequest = engineWarmupContext
        if (!engineWarmupInFlight || result.ticket != engineWarmupTicket || result.request != currentRequest) {
            (result as? EngineWarmupResult.Prepared)?.engine?.close()
            return
        }
        engineWarmupInFlight = false
        engineWarmupTicket = null
        when (result) {
            is EngineWarmupResult.Unavailable -> {
                unavailableEngineWarmupContext = result.request
            }

            is EngineWarmupResult.Prepared -> {
                val session = activeSession
                // The isolated stego editor owns a separate engine. Defer external-engine
                // adoption so its unrelated warmup cannot revoke a prepared one-shot commit.
                if (session == null || !isWarmupSessionCurrent(session, result.request) || inputView?.isTextStegoOpen == true) {
                    result.engine.close()
                    engineWarmupRetry = true
                    return
                }
                var transferred = false
                try {
                    // Engine replacement revokes editor writes. An unused paste consent
                    // contains no engine state and still requires a new foreground tap.
                    modelRanking.invalidate()
                    registerInteraction(preservePasteConsent = true, preserveCopyConfirmation = true, preserveStegoPaste = true)
                    transferred = session.controller.adoptPreparedEngine(result.engine)
                    if (transferred) {
                        installedEngineWarmupContext = result.request
                        unavailableEngineWarmupContext = null
                        engineWarmupRetry = false
                        inputView?.let(::renderLocalPanels)
                    } else {
                        engineWarmupRetry = true
                    }
                } finally {
                    if (!transferred) result.engine.close()
                }
            }
        }
        renderEngineStatus()
    }

    private fun isWarmupSessionCurrent(
        session: InputSession?,
        request: EngineWarmupRequest,
    ): Boolean = session != null && activeSession === session &&
        session.token == request.sessionToken &&
        session.packageName == request.packageName &&
        session.controller.state.language == request.language &&
            session.controller.state.languagePackKey == request.languagePackKey &&
            session.controller.state.privacy == request.privacy &&
            sessionChineseOptions == request.chineseOptions &&
            configuredChineseOptions == request.chineseOptions

    private fun cancelEngineWarmup(clearInstalled: Boolean = false) {
        engineWarmupCoordinator?.cancel()
        engineWarmupTicket = null
        engineWarmupContext = null
        engineWarmupInFlight = false
        engineWarmupRetry = false
        unavailableEngineWarmupContext = null
        if (clearInstalled) installedEngineWarmupContext = null
    }

    private fun switchTo(language: InputLanguage) {
        val languageChanged = controller?.state?.language != language
        if (languageChanged) {
            cancelEngineWarmup(clearInstalled = true)
            val packKey = graph.settings.lastLanguagePackKey.takeIf {
                graph.settings.lastLanguage == language
            }
            controller?.setLanguage(language, packKey)
        }
        // A repeated subtype callback for the same language must not discard
        // a language pack selected for that language. Only a persisted
        // cross-language change makes the old pack invalid.
        if (graph.settings.lastLanguage != language) {
            graph.settings.selectBuiltInLanguage(language)
            refreshConfiguredSettings()
        }
        activeSession?.let { scheduleEngineWarmup(it, force = true) }
    }

    private fun launchActivity(activityClass: Class<*>) {
        startActivity(Intent(this, activityClass).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun endInputSession(reset: Boolean) {
        cancelLocalDictation()
        hardwareEngineDemand = false
        textStego?.close()
        graph.stegoHandoff.leavePasteEditor()
        inputView?.closeAuxiliaryInput()
        cancelDeviceAgentTask()
        searchDraft.close()
        handwritingCoordinator?.invalidate()
        inputView?.closeHandwriting()
        aiDraft.close()
        deviceAgentDraft.close()
        inputView?.setAiDeviceAgentMode(false)
        inputView?.cancelPendingGestures()
        clipboardCopy.leaveEditor()
        inputView?.renderCopyConfirmation(null)
        registerInteraction(preservePasteConsent = true, preserveCopyConfirmation = true, preserveStegoPaste = true)
        graph.securePaste.leaveEditor()
        nativeRetryRequested = false
        invalidatePendingPersonalization()
        cancelEngineWarmup(clearInstalled = true)
        clearLocalPanelCaches()
        activeSession?.let { session ->
            if (reset) session.controller.reset()
            session.controller.close()
        }
        activeSession = null
        controller = null
        editorConnection = null
        inputView?.renderEngineStatus(InputEngineStatus.HIDDEN)
        mainHandler.removeCallbacks(reconversionExpiry)
        reconversionExpiryScheduled = false
        languagePackReloadPending = false
        cancelSecureClipboardRequest()
        invalidateAiRequest()
    }

    private fun clearLocalPanelCaches() {
        localPanelRevision++
        localPanelTask?.cancel(false)
        BoundedExecutors.purge(localDataExecutor)
        recentEmojiCache = emptyList()
        personalExpressionCache = PersonalExpressionsUi()
        personalExpressionRevision = -1L
        inputView?.clearExpressionSession()
        clipboardIndex.clear()
    }

    private fun reconcileLanguagePackSession(session: InputSession) {
        val configuredLanguage = this.configuredLanguage
        val configuredKey = configuredLanguagePackKey
        val currentLanguage = session.controller.state.language
        val currentKey = session.controller.state.languagePackKey
        if (configuredLanguage != currentLanguage || configuredKey != currentKey) {
            if (session.controller.state.snapshot.isComposing) {
                languagePackReloadPending = true
                cancelEngineWarmup(clearInstalled = true)
            } else {
                cancelEngineWarmup(clearInstalled = true)
                session.controller.setLanguage(configuredLanguage, configuredKey)
                languagePackReloadPending = false
                scheduleEngineWarmup(session, force = true)
            }
        } else if (configuredKey != null && graph.languagePackRegistry.contains(configuredKey)) {
            languagePackReloadPending = false
            scheduleEngineWarmup(session)
        } else if (configuredKey != null && graph.isLanguagePackDiscoveryComplete()) {
            // The registry has reached a terminal state and the selected key
            // is no longer available. Clear it before preparing the built-in
            // engine so the stale package cannot be resurrected by a callback.
            graph.settings.lastLanguagePackKey = null
            configuredLanguagePackKey = null
            languagePackReloadPending = true
        } else {
            // Discovery may still be in flight.  Preserve the requested key
            // and retry after the registry callback instead of clearing it.
            languagePackReloadPending = configuredKey != null
        }
        inputView?.let(::renderLocalPanels)
    }

    private fun maybeReloadLanguagePack() {
        val session = activeSession ?: return
        val language = configuredLanguage
        val key = configuredLanguagePackKey
        if (language != session.controller.state.language || key != session.controller.state.languagePackKey) {
            if (session.controller.state.snapshot.isComposing) {
                languagePackReloadPending = true
                return
            }
            cancelEngineWarmup(clearInstalled = true)
            session.controller.setLanguage(language, key)
            languagePackReloadPending = false
            scheduleEngineWarmup(session, force = true)
            inputView?.let(::renderLocalPanels)
            return
        }
        if (key == null) {
            languagePackReloadPending = false
            scheduleEngineWarmup(session)
            return
        }
        if (!graph.languagePackRegistry.contains(key)) return
        languagePackReloadPending = false
        scheduleEngineWarmup(session)
    }

    private fun maybeReloadEngine() {
        val session = activeSession ?: return
        if (configuredLanguagePackKey != null) {
            return
        }
        scheduleEngineWarmup(session)
    }

    private fun reconcileChineseOptions() {
        val configured = configuredChineseOptions
        if (configured == sessionChineseOptions) return
        val session = activeSession ?: return
        if (session.controller.state.snapshot.isComposing) {
            renderEngineStatus()
            return
        }
        cancelEngineWarmup(clearInstalled = true)
        sessionChineseOptions = configured
        if (session.controller.state.language == InputLanguage.CHINESE && session.controller.state.languagePackKey == null) {
            // Retire the native session before the worker can deploy a different prism.
            session.controller.reloadEngineIfIdle()
        }
        renderEngineStatus()
    }

    private fun renderEngineStatus() {
        val session = activeSession
        val state = session?.controller?.state
        val status = when {
            state == null || !state.privacy.suggestionsAllowed || state.language != InputLanguage.CHINESE ||
                state.languagePackKey != null -> InputEngineStatus.HIDDEN
            sessionChineseOptions != configuredChineseOptions -> InputEngineStatus.PENDING_CONFIGURATION
            state.engineDescriptor == null || graph.rime.runtime.state == RimeRuntimeState.FAILED ||
                unavailableEngineWarmupContext != null -> InputEngineStatus.FAILED
            session.matchesWarmup(installedEngineWarmupContext, sessionChineseOptions, nativeRetryRequested) -> InputEngineStatus.READY
            else -> InputEngineStatus.PREPARING
        }
        inputView?.renderEngineStatus(status)
        inputView?.renderChineseOptions(configuredChineseOptions)
        inputView?.renderActiveLayout(sessionChineseOptions.keyboardLayout)
        inputView?.renderActiveDoublePinyin(sessionChineseOptions.effectiveDoublePinyinScheme)
    }

    private fun retryEngine() {
        registerInteraction()
        val session = activeSession ?: return
        nativeRetryRequested = true
        cancelEngineWarmup(clearInstalled = true)
        scheduleEngineWarmup(session, force = true)
        renderEngineStatus()
    }

    private fun glideIdentity(): dev.zeroinput.ime.glide.GlideSessionIdentity? {
        val session = activeSession ?: return null
        val view = inputView ?: return null
        if (!inputViewActive || !graph.settings.glideTypingEnabled || session.controller.state.privacy.isSensitive ||
            session.connectionBinding.resolve(currentInputConnection) == null) return null
        val layout = view.availableGlideLayout ?: return null
        return dev.zeroinput.ime.glide.GlideSessionIdentity(session.token, interactionSequence, layout)
    }

    /** Revokes work authorized in an older UI state. Called only on the IME main thread. */
    private fun registerInteraction(preserveReconversion: Boolean = false, preservePasteConsent: Boolean = false,
        preserveWordAssociations: Boolean = false, preserveCopyConfirmation: Boolean = false, preserveStegoPaste: Boolean = false) {
        cancelLocalDictation()
        editorConnection?.cancelCommitConfirmation()
        if (!preserveStegoPaste) graph.stegoHandoff.cancelPaste()
        glideInput?.invalidate()
        if (!preserveWordAssociations) controller?.invalidateWordAssociations()
        modelRanking.interaction()
        interactionSequence++
        if (!preservePasteConsent) cancelPasteConsent()
        clipboardGuide.close()
        if (!preserveCopyConfirmation) clipboardCopy.cancel()
        cancelSecureClipboardRequest()
        if (!preserveReconversion) controller?.invalidateReconversion()
    }

    private fun invalidatePendingPersonalization() {
        invalidatePersonalizationSessionWork()
        graph.personalization.invalidatePendingWrites()
    }

    private fun invalidatePersonalizationSessionWork() {
        glideInput?.invalidate()
        modelRanking.invalidate()
        personalizationWriteGeneration.incrementAndGet()
    }

    private fun cancelSecureClipboardRequest() {
        selectionReader.cancel()
        secureClipboardRequest?.task?.cancel(true)
        BoundedExecutors.purge(secureClipboardExecutor)
        secureClipboardRequest = null
    }

    private fun modelRankingAllowed(): Boolean = inputViewActive && configuredModelRanking &&
        configuredPrivacy.learningEnabled && !configuredPrivacy.incognitoMode &&
        activeSession?.connectionBinding?.resolve(currentInputConnection) != null &&
        controller?.state?.let { it.language == InputLanguage.CHINESE && it.languagePackKey == null &&
            it.privacy.personalizationAllowed && !it.privacy.isSensitive } == true

    private fun refreshModelRanking() {
        modelRanking.refresh(inputView?.modelRankingSurfaceAvailable == true)
    }

    private fun clearSecureClipboardRequest(request: SecureClipboardRequest) {
        if (secureClipboardRequest === request) {
            request.task?.cancel(true)
            BoundedExecutors.purge(secureClipboardExecutor)
            secureClipboardRequest = null
        }
    }

    private fun isSessionActive(session: InputSession, connection: InputConnection): Boolean =
        activeSession === session && session.token == sessionSequence &&
            session.connectionBinding.connection === connection &&
            currentInputConnection === connection

    private data class InputSession(
        val token: Long,
        val controller: InputSessionController,
        val connectionBinding: SessionConnectionBinding,
        val packageName: String?,
        var subtype: InputMethodSubtype?,
    ) {
        fun matchesWarmup(request: EngineWarmupRequest?, options: ChineseInputOptions, retry: Boolean): Boolean {
            val state = controller.state
            return request != null && request.sessionToken == token && request.packageName == packageName &&
                request.language == state.language && request.languagePackKey == state.languagePackKey &&
                request.privacy == state.privacy && request.chineseOptions == options && request.retryInitialization == retry
        }

        fun warmupRequest(options: ChineseInputOptions, retry: Boolean): EngineWarmupRequest = EngineWarmupRequest(
            sessionToken = token,
            language = controller.state.language,
            languagePackKey = controller.state.languagePackKey,
            packageName = packageName,
            privacy = controller.state.privacy,
            chineseOptions = options,
            retryInitialization = retry,
        )
    }

    private class SessionConnectionBinding(initial: InputConnection?) {
        /**
         * The connection is captured when the input session starts.  A null
         * connection is deliberately not resolved later: doing so could bind
         * an authentication result to a different editor after a client
         * switch.
         */
        val connection: InputConnection? = initial

        fun resolve(current: InputConnection?): InputConnection? =
            connection?.takeIf { it === current }
    }

    private data class SecureClipboardRequest(
        val id: String,
        val session: InputSession,
        val connection: InputConnection,
        val interaction: Long,
    ) {
        @Volatile
        var task: Future<*>? = null
    }
}
