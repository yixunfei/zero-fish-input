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
import dev.zeroinput.ime.management.ManagementTaskRunner
import dev.zeroinput.ime.management.installDocument
import dev.zeroinput.engine.rime.RimeRuntimeState
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.languagepack.LanguagePackLanguage
import dev.zeroinput.languagepack.InstalledLanguagePack
import dev.zeroinput.userdata.AiConfiguration

class MainActivity : AppCompatActivity() {
    private var incognitoDialog: androidx.appcompat.app.AlertDialog? = null
    private var importDialog: androidx.appcompat.app.AlertDialog? = null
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
    private var chineseObserver: AutoCloseable? = null
    private var languagePackObserver: AutoCloseable? = null
    private var lexiconFailureObserver: AutoCloseable? = null
    private var deletionObserver: AutoCloseable? = null
    private val enableGuide = dev.zeroinput.ime.clipboard.ClipboardEnableGuide()
    private var clipboardAuthGeneration = 0L
    private var clipboardAuthRequest: AuthenticationBroker.RequestHandle? = null
    private var aiConfig = AiConfiguration()
    private enum class AiSettingsState { LOADING, READY, FAILED }
    private var aiSettingsState = AiSettingsState.LOADING
    private val aiConfigReady get() = aiSettingsState == AiSettingsState.READY
    private var aiReadGeneration = 0L
    private var aiDialog: AiProviderSettingsDialog? = null
    private var failedAiWrite: ((Boolean) -> Unit)? = null
    private var deletionDialog: androidx.appcompat.app.AlertDialog? = null
    private var languagePackRemoval: Pair<InstalledLanguagePack, androidx.appcompat.app.AlertDialog>? = null
    private var languagePackSwitch: androidx.appcompat.app.AlertDialog? = null
    private var languagePackOperationGeneration = 0L
    private val operations = SettingsTaskRunner(
        worker = java.util.concurrent.Executor { graph.languagePackExecutor.execute(it) },
        post = { callback -> runOnUiThread { callback() } },
        isActive = { !isFinishing && !isDestroyed },
        onFailure = ::showOperationFailure,
    )
    private val packImports = ManagementTaskRunner(
        worker = worker,
        post = { callback -> runOnUiThread { callback() } },
        isActive = { !isFinishing && !isDestroyed },
        onBusy = {},
        onFailure = { showOperationFailure() },
    )

    private fun showOperationFailure() {
        Toast.makeText(this, R.string.operation_failed, Toast.LENGTH_LONG).show()
        render()
    }

    private val languagePackPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val resolver = applicationContext.contentResolver
        val app = graph
        packImports.execute(
            work = { current ->
                val pack = app.languagePacks.installDocument(resolver, uri, current)
                pack to app.refreshAfterLanguagePackImport(pack)
            },
        ) { (pack, refreshed) ->
            if (refreshed) {
                Toast.makeText(this, getString(R.string.language_pack_imported, pack.manifest.displayName), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, R.string.language_pack_refresh_pending, Toast.LENGTH_LONG).show()
            }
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
        screen.onCategoryChanged = {
            categoryBack.isEnabled = it != SettingsCategory.HOME
            if (it != SettingsCategory.AI) intent.removeExtra(EXTRA_AI_SETTINGS)
            if (it == SettingsCategory.INPUT || it == SettingsCategory.DICTIONARIES) render()
        }
        screen.restoreNavigation(savedInstanceState)
        if (savedInstanceState == null) openRequestedPage(intent)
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
        chineseObserver = graph.settings.observeChineseOptions {
            if (screen.category == SettingsCategory.INPUT && !isFinishing && !isDestroyed) render()
        }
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
        aiSettingsState = AiSettingsState.LOADING
        aiConfig = aiConfig.withoutCredentials()
        screen.setAiControlsEnabled(false)
        graph.readAiConfiguration(forEditing = true) { result -> runOnUiThread {
            if (!isFinishing && !isDestroyed && token == aiReadGeneration) {
                aiConfig = result.getOrDefault(AiConfiguration())
                aiSettingsState = if (result.isSuccess) AiSettingsState.READY else AiSettingsState.FAILED
                render()
                finishAiRecovery()
                openPendingAiSettings()
            }
        } }
    }

    private fun finishAiRecovery() {
        val completed = failedAiWrite ?: return
        failedAiWrite = null
        val owner = aiDialog
        owner?.recoverAfterFailure(aiConfigReady) {
            if (owner === aiDialog && !isFinishing && !isDestroyed) {
                failedAiWrite = completed
                reloadAiConfiguration()
            }
        }
        if (aiConfigReady || owner?.isShowing != true) completed(false)
    }

    private fun openPendingAiSettings() {
        if (!aiConfigReady || screen.category != SettingsCategory.AI ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            !intent.getBooleanExtra(EXTRA_AI_SETTINGS, false)) return
        intent.removeExtra(EXTRA_AI_SETTINGS)
        showAiSettings()
    }

    override fun onPostResume() {
        super.onPostResume()
        openPendingAiSettings()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        screen.saveNavigation(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openRequestedPage(intent)
    }

    private fun openRequestedPage(request: Intent) {
        if (request.getBooleanExtra(EXTRA_AI_SWITCH, false)) {
            // This exported entry can navigate to the switch but can never enable AI.
            request.removeExtra(EXTRA_AI_SWITCH)
            request.removeExtra(EXTRA_AI_SETTINGS)
            screen.showAiSwitch()
        } else if (request.getBooleanExtra(EXTRA_AI_SETTINGS, false)) {
            screen.showAiSwitch()
            openPendingAiSettings()
        } else if (request.getBooleanExtra(EXTRA_FUZZY_SETTINGS, false)) {
            screen.post { screen.showFuzzySettings() }
        }
    }

    companion object {
        const val EXTRA_FUZZY_SETTINGS = "dev.zeroinput.ime.FUZZY_SETTINGS"
        const val EXTRA_AI_SETTINGS = "dev.zeroinput.ime.AI_SETTINGS"
        const val EXTRA_AI_SWITCH = "dev.zeroinput.ime.AI_SWITCH"
    }

    override fun onDestroy() {
        aiReadGeneration++
        failedAiWrite = null
        aiConfig = AiConfiguration()
        aiSettingsState = AiSettingsState.LOADING
        deletionDialog?.dismiss()
        deletionDialog = null
        personalRankingDialog?.dismiss()
        personalRankingDialog = null
        deletionObserver?.close()
        deletionObserver = null
        aiDialog?.dismiss()
        aiDialog = null
        packImports.close()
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
        screen.onAboutRequested = { showAboutDialog(this) }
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
        screen.onPrivateDraftChanged = { enable ->
            confirmVaultEnable(enable, privateDraft = true) { setPrivateDraftEnabled(enable) }
        }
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
        screen.onVoiceInputRequested = {
            startActivity(dev.zeroinput.ime.localmodel.LocalModelSettingsActivity.voiceInput(this))
        }
        bindAiSettings()
        screen.onInterfaceLanguageChanged = { tag ->
            AppCompatDelegate.setApplicationLocales(
                if (tag == "system") LocaleListCompat.getEmptyLocaleList()
                else LocaleListCompat.forLanguageTags(tag),
            )
        }
        screen.onAppearanceRequested = { startActivity(Intent(this, KeyboardAppearanceActivity::class.java)) }
        screen.bindChineseOptions { graph.settings.chineseInputOptions }
        screen.onChineseOptionsChanged = { graph.settings.chineseInputOptions = it; render() }
        screen.onModelRankingChanged = { graph.settings.experimentalModelRanking = it; render() }
        screen.onBuiltInEngineSelected = { selectKeyboardLanguage(InputLanguage.CHINESE, null) }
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

    private fun selectKeyboardLanguage(language: InputLanguage?, pack: InstalledLanguagePack?) {
        if (isFinishing || isDestroyed || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val subtype = if (isCurrentIme()) {
            getSystemService(InputMethodManager::class.java).currentInputMethodSubtype
        } else null
        if (pack != null && (!pack.enabled || !languagePackRowCurrent(pack) || !graph.languagePackRegistry.contains(pack.key))) return
        if (language == null) {
            Toast.makeText(this, R.string.language_pack_unsupported, Toast.LENGTH_SHORT).show()
        } else if (graph.settings.selectCompatibleLanguage(language, pack?.key, subtype)) {
            if (pack != null) Toast.makeText(this, R.string.language_pack_selected, Toast.LENGTH_SHORT).show()
        } else {
            val target = if (language == InputLanguage.ENGLISH) R.string.subtype_english else R.string.subtype_chinese
            val action = if (pack == null) R.string.select_builtin_chinese else R.string.language_pack_use
            languagePackSwitch?.dismiss()
            languagePackSwitch = MaterialAlertDialogBuilder(this)
                .setMessage(getString(R.string.language_pack_switch_first, getString(target), getString(action)))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.setting_switch) { source, _ ->
                    if (source === languagePackSwitch && !isFinishing && !isDestroyed &&
                        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                        (pack == null || languagePackRowCurrent(pack))) screen.onSwitchRequested()
                }
                .setOnDismissListener { if (it === languagePackSwitch) languagePackSwitch = null }
                .show()
        }
        render()
    }

    private fun setLanguagePackEnabled(pack: InstalledLanguagePack, enabled: Boolean) {
        val ticket = ++languagePackOperationGeneration
        val app = graph
        operations.execute({ app.changeLanguagePack(pack, enabled) }) { refreshed ->
            if (ticket != languagePackOperationGeneration) return@execute
            if (!refreshed) Toast.makeText(this, R.string.language_pack_refresh_pending, Toast.LENGTH_LONG).show()
            render()
        }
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
        val app = graph
        operations.execute({ app.changeLanguagePack(pack, enabled = null) }) { refreshed ->
            Toast.makeText(this, if (refreshed) R.string.language_pack_deleted
                else R.string.language_pack_refresh_pending, Toast.LENGTH_LONG).show()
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
        screen.onAiRetryRequested = {
            if (aiSettingsState == AiSettingsState.FAILED && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                reloadAiConfiguration()
            }
        }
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
        closeImportDialog()
        val prefs = graph.clipboardGuardPreferences
        val (before, revision) = prefs.snapshot()
        if (!enable) {
            prefs.options = before.copy(foregroundImport = false)
            render()
            return
        }
        render()
        if (!graph.settings.secureClipboardEnabled || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val automatic = before.clearMode == dev.zeroinput.ime.clipboardguard.ClipboardClearMode.AUTOMATIC
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.import_enable)
            .setMessage(if (automatic) R.string.import_enable_conflict else R.string.import_disclosure)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.import_enable) { source, _ ->
                if (source !== importDialog || importDialog?.isShowing != true || isFinishing || isDestroyed ||
                    !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@setPositiveButton
                importDialog = null
                if (graph.settings.secureClipboardEnabled) {
                    prefs.replaceIfCurrent(revision, before.copy(foregroundImport = true, clearMode = if (automatic)
                        dev.zeroinput.ime.clipboardguard.ClipboardClearMode.NONE else before.clearMode))
                }
                render()
            }.create()
        importDialog = dialog
        dialog.setOnDismissListener { if (importDialog === dialog) importDialog = null }
        dialog.show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).filterTouchesWhenObscured = true
    }

    private fun closeImportDialog() {
        importDialog?.dismiss()
        importDialog = null
    }

    private fun confirmVaultEnable(enable: Boolean, privateDraft: Boolean = false, action: () -> Unit) {
        if (enable && !graph.settings.secureClipboardEnabled) {
            render()
            if (clipboardAuthRequest != null || enableGuide.isShowing) return
            if (privateDraft) enableGuide.showPrivateDraft(screen, onContinue = action)
            else enableGuide.show(screen, onContinue = action)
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
        aiSettingsState = AiSettingsState.LOADING
        screen.setAiControlsEnabled(false)
        graph.updateAiConfiguration(next) { success -> runOnUiThread {
            if (isFinishing || isDestroyed || token != aiReadGeneration) { completed(false); return@runOnUiThread }
            if (success) {
                aiConfig = next
                aiSettingsState = AiSettingsState.READY
                render()
                completed(true)
            } else {
                // The write may have reached storage. Re-read before unlocking the draft, never replay it.
                failedAiWrite = completed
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
        closeImportDialog()
        super.onPause()
    }

    override fun onStop() {
        chineseObserver?.close()
        chineseObserver = null
        packImports.cancel()
        screen.closeKeyboardPractice()
        languagePackRemoval?.second?.dismiss()
        languagePackSwitch?.dismiss()
        languagePackSwitch = null
        deletionDialog?.dismiss()
        deletionDialog = null
        contentResolver.unregisterContentObserver(defaultImeObserver)
        incognitoDialog?.dismiss()
        incognitoDialog = null
        deletionObserver?.close()
        deletionObserver = null
        aiReadGeneration++
        failedAiWrite = null
        aiConfig = AiConfiguration()
        aiSettingsState = AiSettingsState.LOADING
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
        deletionDialog?.dismiss()
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ai_clear_data)
            .setMessage(R.string.ai_data_clear_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { source, _ ->
                val current = deletionDialog ?: return@setPositiveButton
                if (source !== current || !current.isShowing || isFinishing || isDestroyed ||
                    !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@setPositiveButton
                deletionDialog = null
                aiReadGeneration++
                aiConfig = AiConfiguration()
                aiSettingsState = AiSettingsState.LOADING
                screen.setAiControlsEnabled(false)
                graph.settingsDeletions.submit(SettingsDeletion.AI)
            }
            .create()
        deletionDialog = dialog
        dialog.setOnDismissListener { if (deletionDialog === dialog) deletionDialog = null }
        dialog.show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).filterTouchesWhenObscured = true
    }

    private fun isCurrentIme(): Boolean {
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
        return ComponentName.unflattenFromString(current) == ComponentName(this, ZeroInputService::class.java)
    }

    private fun render() {
        val inputMethodManager = getSystemService(InputMethodManager::class.java)
        val component = ComponentName(this, ZeroInputService::class.java)
        val isEnabled = inputMethodManager.enabledInputMethodList.any {
            it.serviceInfo.packageName == packageName && it.serviceInfo.name == component.className
        }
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
                isCurrent = isCurrentIme(),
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
                        onSelected = { selectKeyboardLanguage(LanguagePackLanguage.fromTag(pack.manifest.languageTag), pack) },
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
        screen.setAiControlsEnabled(aiConfigReady, failed = aiSettingsState == AiSettingsState.FAILED)
    }
}
