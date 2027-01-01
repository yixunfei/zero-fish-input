package dev.zeroinput.ime.settings

import android.content.Context
import dev.zeroinput.ime.localmodel.LocalModelCatalog
import dev.zeroinput.ime.concurrency.recoverable
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.ChineseScript
import dev.zeroinput.engine.api.ChineseKeyboardLayout
import dev.zeroinput.engine.api.DoublePinyinScheme
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import dev.zeroinput.ime.ui.KeyboardAppearance
import dev.zeroinput.ime.ui.KeyboardTheme
import dev.zeroinput.ime.ui.KeyboardHeight
import dev.zeroinput.ime.ui.KeyboardPlacement
import dev.zeroinput.ime.ui.KeyboardPlacementMode
import dev.zeroinput.ai.api.DeviceApprovalMode
import dev.zeroinput.ai.api.DeviceCapabilityScope
import dev.zeroinput.ai.api.DeviceStage6Capability

class SettingsRepository(context: Context) {
    private val preferences = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
    private val aiDisplayPreferences = context.getSharedPreferences(AI_DISPLAY_FILE_NAME, Context.MODE_PRIVATE)
    private val stego = dev.zeroinput.ime.textstego.StegoPreferences(preferences)

    var stegoDefaults: dev.zeroinput.ime.textstego.StegoDefaults
        get() = stego.read()
        set(value) = stego.write(value)

    /**
     * Observes settings changes without exposing the underlying
     * SharedPreferences instance to consumers.  The returned handle is
     * lifecycle-bound and safe to close more than once.
     */
    fun addChangeListener(listener: () -> Unit): AutoCloseable = observePreference(listener) { true }

    internal fun observeChineseOptions(listener: () -> Unit): AutoCloseable =
        observePreference(listener) { it.startsWith("chinese.") }

    internal fun observeSecureClipboardEnabled(listener: () -> Unit): AutoCloseable =
        observePreference(listener) { it == KEY_SECURE_CLIPBOARD }

    internal fun observePersonalPromotionThreshold(listener: () -> Unit): AutoCloseable =
        observePreference(listener) { it == KEY_PERSONAL_PROMOTION_THRESHOLD }

    private fun observePreference(listener: () -> Unit, matches: (String) -> Boolean): AutoCloseable {
        val observer = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
            if (changed == null || matches(changed)) recoverable(listener)
        }
        preferences.registerOnSharedPreferenceChangeListener(observer)
        return object : AutoCloseable {
            override fun close() {
                preferences.unregisterOnSharedPreferenceChangeListener(observer)
            }
        }
    }

    var learningEnabled: Boolean
        get() = preferences.getBoolean(KEY_LEARNING, true)
        set(value) = edit(KEY_LEARNING, value)

    /** Optional opt-in for learning from implicit space/enter commits. */
    var learnFromCommittedText: Boolean
        get() = preferences.getBoolean(KEY_LEARN_FROM_COMMITTED_TEXT, false)
        set(value) = edit(KEY_LEARN_FROM_COMMITTED_TEXT, value)

    var aiPageReferencesEnabled: Boolean
        get() = preferences.getBoolean("ai.pageReferences", false)
        set(value) = edit("ai.pageReferences", value)

    // Display preferences never trigger the global settings observer that tears down IME sessions.
    internal val keyboardModel = LocalModelPreference(aiDisplayPreferences, "local.keyboard")
    internal val assistantModel = LocalModelPreference(aiDisplayPreferences, "local.assistant")

    internal fun clearLocalModelChoices() {
        keyboardModel.selection = null
        assistantModel.selection = null
    }

    var localAiEnabled: Boolean
        get() = preferences.getBoolean("ai.localModels", false)
        set(value) = edit("ai.localModels", value)

    internal var dictationModelId: String
        get() = preferences.getString("input.dictationModel", LocalModelCatalog.DICTATION_ID).orEmpty()
        set(value) {
            require(LocalModelCatalog.speechModel(value) != null)
            preferences.edit().putString("input.dictationModel", value).apply()
        }

    var localDictationEnabled: Boolean
        get() = preferences.getBoolean("input.localDictation", false)
        set(value) = edit("input.localDictation", value)

    /** Controls only local reasoning visibility; reasoning is never insertable. */
    var aiThinkingVisible: Boolean
        get() = aiDisplayPreferences.getBoolean(KEY_AI_THINKING_VISIBLE, true)
        set(value) { aiDisplayPreferences.edit().putBoolean(KEY_AI_THINKING_VISIBLE, value).apply() }

    fun observeAiThinkingVisibility(listener: (Boolean) -> Unit): AutoCloseable {
        val observer = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_AI_THINKING_VISIBLE) listener(aiThinkingVisible)
        }
        aiDisplayPreferences.registerOnSharedPreferenceChangeListener(observer)
        return AutoCloseable { aiDisplayPreferences.unregisterOnSharedPreferenceChangeListener(observer) }
    }

    var deviceAgentEnabled: Boolean
        get() = preferences.getBoolean(KEY_DEVICE_AGENT_ENABLED, false)
        set(value) = edit(KEY_DEVICE_AGENT_ENABLED, value)

    var deviceAgentDisclosureAccepted: Boolean
        get() = preferences.getBoolean(KEY_DEVICE_AGENT_DISCLOSURE, false)
        set(value) = edit(KEY_DEVICE_AGENT_DISCLOSURE, value)

    var deviceAgentStage6DisclosureAccepted: Boolean
        get() = preferences.getBoolean(KEY_DEVICE_AGENT_STAGE6_DISCLOSURE, false)
        set(value) = edit(KEY_DEVICE_AGENT_STAGE6_DISCLOSURE, value)

    var deviceAgentScope: DeviceCapabilityScope
        get() = enumPreference(KEY_DEVICE_AGENT_SCOPE, DeviceCapabilityScope.DISABLED)
        set(value) = preferences.edit().putString(KEY_DEVICE_AGENT_SCOPE, value.name).apply()

    var deviceAgentApprovalMode: DeviceApprovalMode
        get() = enumPreference(KEY_DEVICE_AGENT_APPROVAL, DeviceApprovalMode.EACH_ACTION)
        set(value) = preferences.edit().putString(KEY_DEVICE_AGENT_APPROVAL, value.name).apply()

    var deviceAgentAllowScreenshots: Boolean
        get() = preferences.getBoolean(KEY_DEVICE_AGENT_SCREENSHOTS, false)
        set(value) = edit(KEY_DEVICE_AGENT_SCREENSHOTS, value)

    var deviceAgentAllowedPackages: Set<String>
        get() = preferences.getStringSet(KEY_DEVICE_AGENT_ALLOWLIST, emptySet()).orEmpty().toSet()
        set(value) {
            preferences.edit().putStringSet(KEY_DEVICE_AGENT_ALLOWLIST, value.toSet()).apply()
        }

    /** Missing preferences grant no actions; only explicitly saved categories are allowed. */
    var deviceAgentAllowedCategories: Set<dev.zeroinput.ai.api.DeviceActionCategory>
        get() {
            val values = preferences.getStringSet("ai.device-agent.categories", null)
                ?: return emptySet()
            return dev.zeroinput.ai.api.DeviceActionCategory.entries.filter { it.name in values }.toSet()
        }
        set(value) { preferences.edit().putStringSet("ai.device-agent.categories", value.map { it.name }.toSet()).apply() }

    /** Stage 6 domains require explicit, independent opt-in and default to none. */
    var deviceAgentStage6Capabilities: Set<DeviceStage6Capability>
        get() = preferences.getStringSet(KEY_DEVICE_AGENT_STAGE6, emptySet()).orEmpty()
            .mapNotNull { value -> DeviceStage6Capability.entries.firstOrNull { it.name == value } }.toSet()
        set(value) = preferences.edit().putStringSet(KEY_DEVICE_AGENT_STAGE6, value.map { it.name }.toSet()).apply()

    var experimentalModelRanking: Boolean
        get() = preferences.getBoolean(KEY_MODEL_RANKING, false)
        set(value) = edit(KEY_MODEL_RANKING, value)

    var incognitoMode: Boolean
        get() = preferences.getBoolean(KEY_INCOGNITO, false)
        set(value) = edit(KEY_INCOGNITO, value)

    var secureClipboardEnabled: Boolean
        get() = preferences.getBoolean(KEY_SECURE_CLIPBOARD, false)
        set(value) = edit(KEY_SECURE_CLIPBOARD, value)

    val privateDraftEnabled: Boolean
        get() = preferences.getBoolean(KEY_PRIVATE_DRAFT, false)

    var savePrivateDraftOnSubmit: Boolean
        get() = preferences.getBoolean(KEY_PRIVATE_DRAFT_COPY, true)
        set(value) = edit(KEY_PRIVATE_DRAFT_COPY, value)

    internal fun setPrivateDraftEnabled(enabled: Boolean, grant: dev.zeroinput.security.AuthenticationGrant): Boolean {
        if (!grant.consume() || privateDraftEnabled == enabled) return false
        preferences.edit().apply {
            putBoolean(KEY_PRIVATE_DRAFT, enabled)
            if (enabled) putBoolean(KEY_SECURE_CLIPBOARD, true)
        }.apply()
        return true
    }

    var hapticFeedbackEnabled: Boolean
        get() = preferences.getBoolean(KEY_HAPTICS, true)
        set(value) = edit(KEY_HAPTICS, value)

    var soundEffectsEnabled: Boolean
        get() = preferences.getBoolean(KEY_SOUND_EFFECTS, false)
        set(value) = edit(KEY_SOUND_EFFECTS, value)

    var glideTypingEnabled: Boolean
        get() = preferences.getBoolean("keyboard.glide", true)
        set(value) = edit("keyboard.glide", value)

    var wordAssociationsEnabled: Boolean
        get() = preferences.getBoolean(KEY_WORD_ASSOCIATIONS, true)
        set(value) = edit(KEY_WORD_ASSOCIATIONS, value)

    var personalPromotionThreshold: Int
        get() = preferences.getInt(KEY_PERSONAL_PROMOTION_THRESHOLD, DEFAULT_PERSONAL_PROMOTION_THRESHOLD)
            .coerceIn(1, MAX_PERSONAL_PROMOTION_THRESHOLD)
        set(value) = preferences.edit().putInt(KEY_PERSONAL_PROMOTION_THRESHOLD, value.coerceIn(1, MAX_PERSONAL_PROMOTION_THRESHOLD)).apply()

    var pairedSymbolsEnabled: Boolean
        get() = preferences.getBoolean(KEY_PAIRED_SYMBOLS, true)
        set(value) = edit(KEY_PAIRED_SYMBOLS, value)

    @set:Synchronized
    var keyboardAppearance: KeyboardAppearance
        get() = AppearancePreferences(preferences).read()
        set(value) { AppearancePreferences(preferences).write(value) }

    @Synchronized
    internal fun editKeyboardAppearance(edit: KeyboardAppearance.() -> KeyboardAppearance): KeyboardAppearance {
        val next = keyboardAppearance.edit().sanitized()
        keyboardAppearance = next
        return next
    }

    @set:Synchronized
    var lastLanguage: InputLanguage
        get() = runCatching {
            InputLanguage.valueOf(preferences.getString(KEY_LANGUAGE, InputLanguage.CHINESE.name).orEmpty())
        }.getOrDefault(InputLanguage.CHINESE)
        set(value) = preferences.edit().putString(KEY_LANGUAGE, value.name).apply()

    /** Observers always see the new built-in language together with the cleared package. */
    fun selectBuiltInLanguage(language: InputLanguage) {
        selectLanguage(language, null)
    }

    @Synchronized
    fun selectLanguage(language: InputLanguage, packKey: String?) {
        preferences.edit().putString(KEY_LANGUAGE, language.name).putString(KEY_LANGUAGE_PACK, packKey).apply()
    }

    /** Reconcile against the published registry without clearing a concurrent new selection. */
    @Synchronized
    internal fun reconcileLanguagePack(supports: (String, InputLanguage) -> Boolean) {
        val key = lastLanguagePackKey ?: return
        if (!supports(key, lastLanguage)) lastLanguagePackKey = null
    }

    fun keyboardPlacement(landscape: Boolean): KeyboardPlacement {
        val prefix = if (landscape) "placement.landscape." else "placement.portrait."
        return KeyboardPlacement(
            mode = KeyboardPlacementMode.entries.firstOrNull { it.name == preferences.getString(prefix + "mode", null) }
                ?: KeyboardPlacementMode.DOCKED,
            oneHandWidth = preferences.getFloat(prefix + "handWidth", 0.82f),
            floatingWidth = preferences.getFloat(prefix + "floatWidth", 0.86f),
            horizontalPosition = preferences.getFloat(prefix + "x", 0.5f),
            verticalPosition = preferences.getFloat(prefix + "y", 0.8f),
            heightScale = preferences.getFloat(prefix + "height", 1f),
        ).sanitized()
    }

    fun saveKeyboardPlacement(landscape: Boolean, value: KeyboardPlacement) {
        val prefix = if (landscape) "placement.landscape." else "placement.portrait."
        val state = value.sanitized()
        preferences.edit().putString(prefix + "mode", state.mode.name)
            .putFloat(prefix + "handWidth", state.oneHandWidth).putFloat(prefix + "floatWidth", state.floatingWidth)
            .putFloat(prefix + "x", state.horizontalPosition).putFloat(prefix + "y", state.verticalPosition)
            .putFloat(prefix + "height", state.heightScale).apply()
    }

    @set:Synchronized
    var lastLanguagePackKey: String?
        get() = preferences.getString(KEY_LANGUAGE_PACK, null)
        set(value) {
            preferences.edit().apply {
                if (value == null) remove(KEY_LANGUAGE_PACK) else putString(KEY_LANGUAGE_PACK, value)
            }.apply()
        }

    var chineseInputOptions: ChineseInputOptions
        get() = ChineseInputOptions(
            script = if (preferences.getBoolean(KEY_SIMPLIFIED, true)) ChineseScript.SIMPLIFIED else ChineseScript.TRADITIONAL,
            abbreviatedPinyin = preferences.getBoolean(KEY_ABBREVIATED, true),
            fuzzyPinyinMask = preferences.getInt(KEY_FUZZY, 0)
                .takeIf { it in 0..ChineseInputOptions.MAX_FUZZY_PINYIN_MASK } ?: 0,
            chinesePunctuation = preferences.getBoolean(KEY_CHINESE_PUNCTUATION, true),
            candidatePageSize = preferences.getInt(KEY_PAGE_SIZE, 8).takeIf { it in ChineseInputOptions.PAGE_SIZES } ?: 8,
            keyboardLayout = if (preferences.getBoolean(KEY_NINE_KEY, false)) ChineseKeyboardLayout.NINE_KEY else ChineseKeyboardLayout.FULL,
            experimentalTypoCorrection = preferences.getBoolean(KEY_TYPO_CORRECTION, false),
            fuzzyPinyinEnabled = preferences.getBoolean(KEY_FUZZY_ENABLED, true),
            doublePinyinScheme = DoublePinyinScheme.entries.firstOrNull {
                it.name == preferences.getString(KEY_DOUBLE_PINYIN, null)
            } ?: DoublePinyinScheme.OFF,
        )
        set(value) {
            preferences.edit()
                .putBoolean(KEY_SIMPLIFIED, value.script == ChineseScript.SIMPLIFIED)
                .putBoolean(KEY_ABBREVIATED, value.abbreviatedPinyin)
                .putInt(KEY_FUZZY, value.fuzzyPinyinMask)
                .putBoolean(KEY_FUZZY_ENABLED, value.fuzzyPinyinEnabled)
                .putBoolean(KEY_CHINESE_PUNCTUATION, value.chinesePunctuation)
                .putInt(KEY_PAGE_SIZE, value.candidatePageSize)
                .putBoolean(KEY_NINE_KEY, value.keyboardLayout == ChineseKeyboardLayout.NINE_KEY)
                .putString(KEY_DOUBLE_PINYIN, value.doublePinyinScheme.name)
                .putBoolean(KEY_TYPO_CORRECTION, value.experimentalTypoCorrection)
                .apply()
        }

    fun privacyConfiguration() = PrivacyConfiguration(
        learningEnabled = learningEnabled,
        incognitoMode = incognitoMode,
    )

    private fun edit(key: String, value: Boolean) {
        preferences.edit().putBoolean(key, value).apply()
    }

    private inline fun <reified T : Enum<T>> enumPreference(key: String, fallback: T): T =
        runCatching { enumValueOf<T>(preferences.getString(key, fallback.name).orEmpty()) }.getOrDefault(fallback)

    private companion object {
        const val FILE_NAME = "zeroinput-settings"
        const val AI_DISPLAY_FILE_NAME = "zeroinput-ai-display"
        const val KEY_AI_THINKING_VISIBLE = "thinking-visible"
        const val KEY_LEARNING = "learning.enabled"
        const val KEY_LEARN_FROM_COMMITTED_TEXT = "learning.from-committed-text"
        const val KEY_INCOGNITO = "privacy.incognito"
        const val KEY_SECURE_CLIPBOARD = "secure-clipboard.enabled"
        const val KEY_PRIVATE_DRAFT = "privacy.private-draft"
        const val KEY_PRIVATE_DRAFT_COPY = "privacy.private-draft-save-on-submit"
        const val KEY_HAPTICS = "keyboard.haptics"
        const val KEY_SOUND_EFFECTS = "keyboard.sound-effects"
        const val KEY_WORD_ASSOCIATIONS = "keyboard.word-associations"
        const val KEY_PERSONAL_PROMOTION_THRESHOLD = "learning.personal-promotion-threshold"
        const val DEFAULT_PERSONAL_PROMOTION_THRESHOLD = 1
        const val MAX_PERSONAL_PROMOTION_THRESHOLD = 100
        const val KEY_PAIRED_SYMBOLS = "keyboard.paired-symbols"
        const val KEY_THEME = "keyboard.theme"
        const val KEY_HEIGHT = "keyboard.height"
        const val KEY_LANGUAGE = "keyboard.language"
        const val KEY_LANGUAGE_PACK = "keyboard.language-pack"
        const val KEY_SIMPLIFIED = "chinese.simplified"
        const val KEY_ABBREVIATED = "chinese.abbreviated"
        const val KEY_FUZZY = "chinese.fuzzy-mask"
        const val KEY_FUZZY_ENABLED = "chinese.fuzzy-enabled"
        const val KEY_CHINESE_PUNCTUATION = "chinese.punctuation"
        const val KEY_PAGE_SIZE = "chinese.page-size"
        const val KEY_NINE_KEY = "chinese.nine-key"
        const val KEY_DOUBLE_PINYIN = "chinese.double-pinyin"
        const val KEY_TYPO_CORRECTION = "chinese.experimental-typo-correction"
        const val KEY_MODEL_RANKING = "chinese.experimental-model-ranking"
        const val KEY_DEVICE_AGENT_ENABLED = "ai.device-agent.enabled"
        const val KEY_DEVICE_AGENT_DISCLOSURE = "ai.device-agent.disclosure"
        const val KEY_DEVICE_AGENT_STAGE6_DISCLOSURE = "ai.device-agent.stage6-disclosure"
        const val KEY_DEVICE_AGENT_SCOPE = "ai.device-agent.scope"
        const val KEY_DEVICE_AGENT_APPROVAL = "ai.device-agent.approval"
        const val KEY_DEVICE_AGENT_SCREENSHOTS = "ai.device-agent.screenshots"
        const val KEY_DEVICE_AGENT_ALLOWLIST = "ai.device-agent.allowlist"
        const val KEY_DEVICE_AGENT_STAGE6 = "ai.device-agent.stage6-capabilities"
    }
}
