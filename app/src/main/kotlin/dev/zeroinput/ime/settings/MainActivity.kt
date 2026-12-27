package dev.zeroinput.ime.settings

import android.content.ComponentName
import android.content.Intent
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.Lifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ime.R
import dev.zeroinput.ime.launchSystemPage
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ZeroInputService
import dev.zeroinput.ime.auth.AuthenticationBroker
import dev.zeroinput.ime.clipboardguard.ClipboardGuardSettingsActivity
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.engine.rime.RimeRuntimeState
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.languagepack.LanguagePackLanguage
import dev.zeroinput.languagepack.InstalledLanguagePack
import dev.zeroinput.userdata.AiConfiguration

class MainActivity : AppCompatActivity() {
    private var incognitoDialog: androidx.appcompat.app.AlertDialog? = null
    private var personalRankingDialog: androidx.appcompat.app.AlertDialog? = null
    private val graph by lazy { (application as ZeroInputApplication).graph }
    private val worker = BoundedExecutors.singleThread(
        name = "zeroinput-settings",
        queueCapacity = 8,
    )
    private lateinit var screen: SettingsScreenView
    private val defaultImeObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (!isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) render()
        }
    }
    private var runtimeObserver: AutoCloseable? = null
    private var languagePackObserver: AutoCloseable? = null
    private var lexiconFailureObserver: AutoCloseable? = null
    private var deletionObserver: AutoCloseable? = null
    private val enableGuide = dev.zeroinput.ime.clipboard.ClipboardEnableGuide()
    private var clipboardAuthGeneration = 0L
    private var clipboardAuthRequest: AuthenticationBroker.RequestHandle? = null
    private var aiConfig = AiConfiguration()
    private var aiConfigReady = false
    private var aiReadGeneration = 0L
    private var aiDialog: AiProviderSettingsDialog? = null
    private var deletionDialog: androidx.appcompat.app.AlertDialog? = null
    private var languagePackRemoval: Pair<InstalledLanguagePack, androidx.appcompat.app.AlertDialog>? = null
    private var languagePackOperationGeneration = 0L
    private val operations = SettingsTaskRunner(
        worker = worker,
        post = { callback -> runOnUiThread { callback() } },
        isActive = { !isFinishing && !isDestroyed },
        onFailure = {
            Toast.makeText(this, R.string.operation_failed, Toast.LENGTH_LONG).show()
            render()
        },
    )

    private val languagePackPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        operations.execute(
            work = {
                graph.languagePacks.install(uri).also { graph.refreshLanguagePacks() }
            },
        ) { pack ->
            Toast.makeText(this, getString(R.string.language_pack_imported, pack.manifest.displayName), Toast.LENGTH_SHORT).show()
            render()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screen = SettingsScreenView(this)
        screen.onPublicDictionaryRequested = {
            startActivity(Intent(this, dev.zeroinput.ime.dictionaries.DictionaryManagerActivity::class.java))
        }
        setContentView(screen)
        bindScreen()
        val categoryBack = object : androidx.activity.OnBackPressedCallback(false) {
            override fun handleOnBackPressed() { screen.navigateTo(SettingsCategory.HOME) }
        }
        onBackPressedDispatcher.addCallback(this, categoryBack)
        screen.onCategoryChanged = { categoryBack.isEnabled = it != SettingsCategory.HOME }
        screen.restoreNavigation(savedInstanceState)
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_FUZZY_SETTINGS, false)) {
            screen.post { screen.showFuzzySettings() }
        }
        runtimeObserver = graph.rime.runtime.addStateListener {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) render()
            }
        }
        languagePackObserver = graph.addLanguagePackListener {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    languagePackRemoval?.let { (pack, dialog) ->
                        if (!languagePackIsInstalled(pack)) dialog.dismiss()
                    }
                    render()
                }
            }
        }
        lexiconFailureObserver = graph.userLexicon.addWriteFailureListener { failure ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    val message = if (failure == dev.zeroinput.userdata.UserDictionaryFailure.CAPACITY_EXCEEDED)
                        R.string.user_dictionary_full else R.string.user_dictionary_write_failed
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // The system picker can change the default IME while this Activity stays resumed.
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD), false, defaultImeObserver,
        )
        contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.ENABLED_INPUT_METHODS), false, defaultImeObserver,
        )
    }

    override fun onResume() {
        super.onResume()
        deletionObserver?.close()
        deletionObserver = graph.settingsDeletions.observe({ !isFinishing && !isDestroyed }) { result ->
            if (!isFinishing && !isDestroyed) {
                val message = if (!result.success) R.string.operation_failed else when (result.kind) {
                    SettingsDeletion.PERSONALIZATION -> R.string.personal_data_cleared
                    SettingsDeletion.SECURE_CLIPBOARD -> R.string.secure_clipboard_cleared
                    SettingsDeletion.AI -> R.string.ai_data_cleared
                }
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                if (result.kind == SettingsDeletion.AI) reloadAiConfiguration()
                render()
            }
        }
        reloadAiConfiguration()
        operations.execute({ graph.refreshLanguagePacks() }) { render() }
        render()
    }

    private fun reloadAiConfiguration() {
        val token = ++aiReadGeneration
        graph.readAiConfiguration(forEditing = true) { result -> runOnUiThread {
            if (!isFinishing && !isDestroyed && token == aiReadGeneration) {
                aiConfig = result.getOrDefault(AiConfiguration())
                aiConfigReady = result.isSuccess
                render()
                if (result.isSuccess && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    intent.getBooleanExtra(EXTRA_AI_SETTINGS, false)) {
                    intent.removeExtra(EXTRA_AI_SETTINGS)
                    showAiSettings()
                }
            }
        } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        screen.saveNavigation(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_FUZZY_SETTINGS, false)) screen.post { screen.showFuzzySettings() }
    }

    companion object {
        const val EXTRA_FUZZY_SETTINGS = "dev.zeroinput.ime.FUZZY_SETTINGS"
        const val EXTRA_AI_SETTINGS = "dev.zeroinput.ime.AI_SETTINGS"
    }

    override fun onDestroy() {
        aiReadGeneration++
        aiConfig = AiConfiguration()
        aiConfigReady = false
        personalRankingDialog?.dismiss()
        personalRankingDialog = null
        deletionObserver?.close()
        deletionObserver = null
        aiDialog?.dismiss()
        aiDialog = null
        operations.close()
        clipboardAuthGeneration++
        clipboardAuthRequest?.close()
        clipboardAuthRequest = null
        runtimeObserver?.close()
        runtimeObserver = null
        languagePackObserver?.close()
        languagePackObserver = null
        lexiconFailureObserver?.close()
        lexiconFailureObserver = null
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun bindScreen() {
        screen.onEnableRequested = {
            launchSystemPage { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        }
        screen.onSwitchRequested = {
            launchSystemPage { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
        }
        screen.onLearningChanged = { graph.settings.learningEnabled = it; render() }
        screen.onLearnFromCommittedTextChanged = { graph.settings.learnFromCommittedText = it; render() }
        screen.onPersonalPromotionThresholdRequested = {
            personalRankingDialog?.dismiss()
            personalRankingDialog = PersonalRankingSettings.show(this, graph.settings, ::render)
        }
        screen.onIncognitoChanged = ::setIncognitoEnabled
        screen.onSecureClipboardChanged = { enable -> confirmVaultEnable(enable) { setSecureClipboardEnabled(enable) } }
        screen.onPrivateDraftChanged = { enable -> confirmVaultEnable(enable) { setPrivateDraftEnabled(enable) } }
        screen.onGuideRequested = { enableGuide.show(screen) }
        screen.onPrivateDraftCopyChanged = { graph.settings.savePrivateDraftOnSubmit = it }
        screen.onImportChanged = ::changeForegroundImport
        screen.onImportRequested = { startActivity(Intent(this, dev.zeroinput.ime.clipboard.ForegroundClipboardImportActivity::class.java)) }
        screen.onClipboardGuardRequested = { startActivity(Intent(this, ClipboardGuardSettingsActivity::class.java)) }
        screen.onStegoDefaultsChanged = { graph.settings.stegoDefaults = it; render() }
        screen.onHapticsChanged = { graph.settings.hapticFeedbackEnabled = it; render() }
        screen.onSoundEffectsChanged = { graph.settings.soundEffectsEnabled = it; render() }
        screen.onWordAssociationsChanged = { graph.settings.wordAssociationsEnabled = it; render() }
        screen.onPairedSymbolsChanged = { graph.settings.pairedSymbolsEnabled = it; render() }
        bindAiSettings()
        screen.onInterfaceLanguageChanged = { tag ->
            AppCompatDelegate.setApplicationLocales(
                if (tag == "system") LocaleListCompat.getEmptyLocaleList()
                else LocaleListCompat.forLanguageTags(tag),
            )
        }
        screen.onAppearanceRequested = { startActivity(Intent(this, KeyboardAppearanceActivity::class.java)) }
        screen.onChineseOptionsChanged = { graph.settings.chineseInputOptions = it; render() }
        screen.onModelRankingChanged = { graph.settings.experimentalModelRanking = it; render() }
        screen.onBuiltInEngineSelected = {
            graph.settings.selectBuiltInLanguage(InputLanguage.CHINESE)
            render()
        }
        screen.onDictionaryRequested = { startActivity(Intent(this, UserDictionaryActivity::class.java)) }
        screen.onExpressionsRequested = {
            startActivity(Intent(this, dev.zeroinput.ime.expressions.ExpressionManagerActivity::class.java))
        }
        screen.onPersonalDataClearRequested = ::confirmClearPersonalData
        screen.onSecureClipboardClearRequested = ::confirmClearSecureClipboard
        screen.onSecureClipboardRequested = {
            startActivity(Intent(this, SecureClipboardManagerActivity::class.java))
        }
        screen.onLanguagePackRequested = {
            launchSystemPage { languagePackPicker.launch(arrayOf("application/zip", "application/octet-stream")) }
        }
    }

    // A same-version import can already be installed while the registry still serves the old dictionary.
    private fun languagePackRowCurrent(pack: InstalledLanguagePack): Boolean {
        if (isFinishing || isDestroyed || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return false
        fun matches(current: InstalledLanguagePack) = current.enabled == pack.enabled && current.manifest == pack.manifest
        return graph.installedLanguagePacks().any(::matches) && graph.languagePacks.installedSnapshot().any(::matches)
    }

    private fun selectLanguagePack(pack: InstalledLanguagePack) {
        if (!pack.enabled || !languagePackRowCurrent(pack) || !graph.languagePackRegistry.contains(pack.key)) return
        val language = LanguagePackLanguage.fromTag(pack.manifest.languageTag)
        if (language == null) {
            Toast.makeText(this, R.string.language_pack_unsupported, Toast.LENGTH_SHORT).show()
        } else {
            graph.settings.selectLanguage(language, pack.key)
            Toast.makeText(this, R.string.language_pack_selected, Toast.LENGTH_SHORT).show()
        }
        render()
    }

    private fun setLanguagePackEnabled(pack: InstalledLanguagePack, enabled: Boolean) {
        val ticket = ++languagePackOperationGeneration
        operations.execute({
            val changed = graph.languagePacks.setEnabled(pack, enabled)
            graph.refreshLanguagePacks()
            check(changed)
        }) { if (ticket == languagePackOperationGeneration) render() }
    }

    private fun confirmRemoveLanguagePack(pack: InstalledLanguagePack) {
        if (!languagePackRowCurrent(pack)) return
        val key = pack.key
        val selected = graph.settings.lastLanguagePackKey == key
        val message = buildString {
            if (selected) {
                val language = LanguagePackLanguage.fromTag(pack.manifest.languageTag)
                append(getString(if (language == InputLanguage.ENGLISH) R.string.language_pack_remove_english_fallback
                    else R.string.language_pack_remove_chinese_fallback))
                append("\n\n")
            }
            append(getString(R.string.language_pack_remove_message))
        }
        languagePackRemoval?.second?.dismiss()
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.language_pack_remove_title, pack.manifest.displayName, pack.manifest.version))
            .setMessage(message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.language_pack_remove_confirm) { source, _ ->
                val current = languagePackRemoval?.second ?: return@setPositiveButton
                if (source !== current || !current.isShowing) return@setPositiveButton
                languagePackRemoval = null
                if (languagePackRowCurrent(pack) && selected == (graph.settings.lastLanguagePackKey == key)) {
                    removeLanguagePack(pack)
                }
            }
            .create()
        languagePackRemoval = pack to dialog
        dialog.setOnDismissListener { if (languagePackRemoval?.second === dialog) languagePackRemoval = null }
        dialog.show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).filterTouchesWhenObscured = true
    }

    private fun languagePackIsInstalled(pack: InstalledLanguagePack): Boolean =
        graph.installedLanguagePacks().any { it.manifest == pack.manifest }

    private fun removeLanguagePack(pack: InstalledLanguagePack) {
        operations.execute({
            val removed = graph.languagePacks.remove(pack)
            graph.refreshLanguagePacks()
            check(removed || !languagePackIsInstalled(pack))
            removed
        }) { removed ->
            if (removed) Toast.makeText(this, R.string.language_pack_deleted, Toast.LENGTH_SHORT).show()
            render()
        }
    }

    private fun bindAiSettings() {
        screen.onAiEnabledChanged = { enabled ->
            updateAiConfig {
                copy(
                    enabled = enabled,
                    networkAllowed = if (enabled) networkAllowed else false,
                )
            }
        }
        screen.onAiNetworkChanged = { updateAiConfig { copy(networkAllowed = it) } }
        screen.onAiThinkingVisibleChanged = { graph.settings.aiThinkingVisible = it; render() }
        screen.onLocalModelSettingsRequested = {
            startActivity(Intent(this, dev.zeroinput.ime.localmodel.LocalModelSettingsActivity::class.java))
        }
        screen.onAiSettingsRequested = ::showAiSettings
        screen.onAiAssistantRequested = {
            startActivity(Intent(this, dev.zeroinput.ime.ai.AiAssistantActivity::class.java))
        }
        screen.onAiDataClearRequested = ::confirmClearAiData
        screen.onAiPageSettingsRequested = {
            startActivity(Intent(this, dev.zeroinput.ime.ai.page.PageReferenceSettingsActivity::class.java))
        }
        screen.onAiDeviceAgentSettingsRequested = {
            startActivity(Intent(this, dev.zeroinput.ime.ai.device.DeviceAgentSettingsActivity::class.java))
        }
    }

    private fun changeForegroundImport(enable: Boolean) {
        val prefs = graph.clipboardGuardPreferences
        val before = prefs.options
        if (!enable) {
            prefs.options = before.copy(foregroundImport = false)
            render()
            return
        }
        render()
        if (!graph.settings.secureClipboardEnabled) return
        val automatic = before.clearMode == dev.zeroinput.ime.clipboardguard.ClipboardClearMode.AUTOMATIC
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.import_enable)
            .setMessage(if (automatic) R.string.import_enable_conflict else R.string.import_disclosure)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.import_enable) { _, _ ->
                if (prefs.options == before && graph.settings.secureClipboardEnabled) {
                    prefs.options = before.copy(foregroundImport = true, clearMode = if (automatic)
                        dev.zeroinput.ime.clipboardguard.ClipboardClearMode.NONE else before.clearMode)
                }
                render()
            }.show()
    }

    private fun confirmVaultEnable(enable: Boolean, action: () -> Unit) {
        if (enable && !graph.settings.secureClipboardEnabled) {
            render()
            if (clipboardAuthRequest != null || enableGuide.isShowing) return
            enableGuide.show(screen, onContinue = action)
        } else action()
    }

    private fun setSecureClipboardEnabled(enabled: Boolean) {
        if (!enabled) {
            clipboardAuthGeneration++
            clipboardAuthRequest?.close()
            clipboardAuthRequest = null
            graph.settings.secureClipboardEnabled = false
            render()
            return
        }
        val generation = ++clipboardAuthGeneration
        clipboardAuthRequest?.close()
        clipboardAuthRequest = AuthenticationBroker.requestCancellable(this) authCallback@{ grant ->
            if (generation != clipboardAuthGeneration) return@authCallback
            clipboardAuthRequest = null
            if (isFinishing || isDestroyed) return@authCallback
            if (grant?.consume() == true) graph.settings.secureClipboardEnabled = true
            render()
        }
    }

    private fun setPrivateDraftEnabled(enabled: Boolean) {
        render()
        val generation = ++clipboardAuthGeneration
        clipboardAuthRequest?.close()
        val title = if (enabled) R.string.private_draft_enable else R.string.private_draft_disable
        clipboardAuthRequest = AuthenticationBroker.requestCancellable(this, title) authCallback@{ grant ->
            if (generation != clipboardAuthGeneration) return@authCallback
            clipboardAuthRequest = null
            if (isFinishing || isDestroyed) return@authCallback
            if (grant != null) graph.settings.setPrivateDraftEnabled(enabled, grant)
            render()
        }
    }

    private fun confirmClearPersonalData() {
        deletionDialog?.dismiss()
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.clear_personal_data)
            .setMessage(R.string.clear_personal_data_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.clear_personal_data) { _, _ ->
                graph.settingsDeletions.submit(SettingsDeletion.PERSONALIZATION)
            }
            .create()
        deletionDialog = dialog
        dialog.show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).filterTouchesWhenObscured = true
    }

    private fun confirmClearSecureClipboard() {
        deletionDialog?.dismiss()
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.clear_secure_clipboard)
            .setMessage(R.string.clear_secure_clipboard_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                if (isFinishing || isDestroyed) return@setPositiveButton
                graph.securePaste.cancel()
                graph.settingsDeletions.submit(SettingsDeletion.SECURE_CLIPBOARD)
            }.create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
        }
        deletionDialog = dialog
        dialog.show()
    }

    private fun updateAiConfig(completed: (Boolean) -> Unit = {}, change: AiConfiguration.() -> AiConfiguration) {
        if (!aiConfigReady) { completed(false); return }
        val next = aiConfig.change()
        val token = ++aiReadGeneration
        aiConfig = aiConfig.withoutCredentials()
        aiConfigReady = false
        screen.setAiControlsEnabled(false)
        graph.updateAiConfiguration(next) { success -> runOnUiThread {
            if (isFinishing || isDestroyed || token != aiReadGeneration) { completed(false); return@runOnUiThread }
            // Failure leaves durable settings intact but drops editable secrets.
            // The graph stays revoked until an explicit control operation succeeds.
            aiConfig = if (success) next else AiConfiguration()
            aiConfigReady = success
            render()
            completed(success)
            if (!success) {
                aiDialog?.dismiss()
                aiDialog = null
                reloadAiConfiguration()
            }
            Toast.makeText(this, if (success) R.string.ai_settings_saved else R.string.operation_failed, Toast.LENGTH_SHORT).show()
        } }
    }

    private fun showAiSettings() {
        if (!aiConfigReady || aiDialog?.isShowing == true) return
        aiDialog = AiProviderSettingsDialog(this, { aiConfig }, { next, done -> updateAiConfig(done) { next } }, ::startAiTest, ::startAiDiscovery)
            .also { it.show() }
    }

    private fun startAiTest(draft: AiConfiguration, render: (dev.zeroinput.ime.ai.AiProbeState) -> Unit): AutoCloseable {
        val active = java.util.concurrent.atomic.AtomicBoolean(true)
        val data = graph.aiDataGeneration.current()
        val config = graph.aiConfigurationSnapshot() ?: AiConfiguration()
        val current = { active.get() && !isFinishing && !isDestroyed &&
            graph.aiDataGeneration.isCurrent(data) && graph.aiConfigurationSnapshot() == config }
        val probe = dev.zeroinput.ime.ai.AiProviderProbe(
            provider = { snapshot -> dev.zeroinput.ime.ai.OpenAiCompatibleProvider(
                { if (current()) snapshot else AiConfiguration() },
                graph.aiProbeExecutor, graph.aiCancellationExecutor) },
            current = current,
            post = { callback -> screen.post { callback() } },
            render = render,
        )
        val observer = graph.observeAiConfiguration { screen.post { if (active.get()) probe.cancel() } }
        probe.start(draft.copy(enabled = config.enabled, networkAllowed = config.networkAllowed))
        return AutoCloseable { active.set(false); observer.close(); probe.close() }
    }

    private fun startAiDiscovery(
        draft: AiConfiguration,
        render: (dev.zeroinput.ai.api.AiModelCatalogEvent) -> Unit,
    ): AutoCloseable {
        val active = java.util.concurrent.atomic.AtomicBoolean(true)
        val data = graph.aiDataGeneration.current()
        val saved = graph.aiConfigurationSnapshot()
        val current = { active.get() && !isFinishing && !isDestroyed &&
            graph.aiDataGeneration.isCurrent(data) && graph.aiConfigurationSnapshot() == saved }
        val discovery = dev.zeroinput.ime.ai.AiModelDiscovery(
            provider = { snapshot -> dev.zeroinput.ime.ai.OpenAiCompatibleProvider(
                { if (current()) snapshot else AiConfiguration() }, graph.aiProbeExecutor, graph.aiCancellationExecutor) },
            current = current,
            post = { callback -> screen.post { callback() } },
            render = render,
        )
        val observer = graph.observeAiConfiguration { screen.post { if (active.get()) discovery.cancel() } }
        discovery.start(draft.copy(enabled = saved?.enabled == true, networkAllowed = saved?.networkAllowed == true))
        return AutoCloseable { active.set(false); observer.close(); discovery.close() }
    }

    override fun onPause() {
        enableGuide.close()
        super.onPause()
    }

    override fun onStop() {
        screen.closeKeyboardPractice()
        languagePackRemoval?.second?.dismiss()
        deletionDialog?.dismiss()
        deletionDialog = null
        contentResolver.unregisterContentObserver(defaultImeObserver)
        incognitoDialog?.dismiss()
        incognitoDialog = null
        deletionObserver?.close()
        deletionObserver = null
        aiReadGeneration++
        aiConfig = AiConfiguration()
        aiConfigReady = false
        aiDialog?.dismiss()
        aiDialog = null
        super.onStop()
    }

    private fun setIncognitoEnabled(enabled: Boolean) {
        if (!enabled) {
            incognitoDialog?.dismiss()
            incognitoDialog = null
            graph.settings.incognitoMode = false
            render()
            return
        }
        // Reflect persisted state until the user explicitly accepts the limitation.
        render()
        if (graph.settings.incognitoMode || incognitoDialog != null) return
        incognitoDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.incognito_copy_title)
            .setMessage(R.string.incognito_copy_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.incognito_copy_confirm) { _, _ ->
                if (!isFinishing && !isDestroyed) {
                    graph.settings.incognitoMode = true
                    render()
                }
            }
            .create().also { dialog ->
                dialog.setOnDismissListener { incognitoDialog = null }
                dialog.show()
                dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).filterTouchesWhenObscured = true
            }
    }

    private fun confirmClearAiData() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ai_clear_data)
            .setMessage(R.string.ai_data_clear_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                aiReadGeneration++
                aiConfigReady = false
                screen.setAiControlsEnabled(false)
                graph.settingsDeletions.submit(SettingsDeletion.AI)
            }
            .show()
    }

    private fun render() {
        val inputMethodManager = getSystemService(InputMethodManager::class.java)
        val component = ComponentName(this, ZeroInputService::class.java)
        val isEnabled = inputMethodManager.enabledInputMethodList.any {
            it.serviceInfo.packageName == packageName && it.serviceInfo.name == component.className
        }
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        val engine = when (graph.rime.runtime.state) {
            RimeRuntimeState.READY -> getString(R.string.engine_status_ready)
            RimeRuntimeState.FAILED -> getString(R.string.engine_status_failed)
            RimeRuntimeState.INITIALIZING -> getString(R.string.engine_status_preparing)
            RimeRuntimeState.NOT_INITIALIZED -> getString(R.string.engine_status_waiting)
        }
        val selectedPackKey = graph.settings.lastLanguagePackKey
        screen.render(
            SettingsScreenState(
                isEnabled = isEnabled,
                isCurrent = current == component.flattenToShortString() || current == component.flattenToString(),
                learningEnabled = graph.settings.learningEnabled,
                learnFromCommittedText = graph.settings.learnFromCommittedText,
                personalPromotionThreshold = graph.settings.personalPromotionThreshold,
                incognitoMode = graph.settings.incognitoMode,
                foregroundImport = graph.clipboardGuardPreferences.options.foregroundImport,
                secureClipboardEnabled = graph.settings.secureClipboardEnabled,
                privateDraftEnabled = graph.settings.privateDraftEnabled,
                savePrivateDraftOnSubmit = graph.settings.savePrivateDraftOnSubmit,
                stegoDefaults = graph.settings.stegoDefaults,
                hapticsEnabled = graph.settings.hapticFeedbackEnabled,
                soundEffectsEnabled = graph.settings.soundEffectsEnabled,
                wordAssociationsEnabled = graph.settings.wordAssociationsEnabled,
                pairedSymbolsEnabled = graph.settings.pairedSymbolsEnabled,
                engineStatus = engine,
                chineseOptions = graph.settings.chineseInputOptions,
                experimentalModelRanking = graph.settings.experimentalModelRanking,
                engineCapabilities = graph.rime.descriptor.capabilities,
                languagePacks = graph.installedLanguagePacks().map { pack ->
                    LanguagePackScreenState(
                        displayName = pack.manifest.displayName,
                        languageTag = pack.manifest.languageTag,
                        version = pack.manifest.version,
                        enabled = pack.enabled,
                        selected = selectedPackKey == pack.key &&
                            graph.languagePackRegistry.supports(pack.key, graph.settings.lastLanguage),
                        available = graph.languagePackRegistry.contains(pack.key),
                        onSelected = { selectLanguagePack(pack) },
                        onRemoveRequested = { confirmRemoveLanguagePack(pack) },
                        onEnabledChanged = { enabled -> setLanguagePackEnabled(pack, enabled) },
                    )
                },
                aiEnabled = aiConfig.enabled,
                aiNetworkAllowed = aiConfig.networkAllowed,
                aiEndpoint = aiConfig.activeEndpoint(),
                aiModel = aiConfig.activeModel(),
                aiProviderName = aiConfig.activeProvider()?.name.orEmpty(),
                aiKeyConfigured = aiConfig.hasActiveKey(),
                aiSaveConversations = aiConfig.saveConversations,
                aiThinkingVisible = graph.settings.aiThinkingVisible,
                interfaceLanguageTag = AppCompatDelegate.getApplicationLocales().toLanguageTags(),
            ),
        )
        screen.setAiControlsEnabled(aiConfigReady)
    }
}
