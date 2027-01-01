package dev.zeroinput.ime

import android.text.TextUtils
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodSubtype
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.core.InputSessionController
import dev.zeroinput.ime.input.languageForSubtype
import dev.zeroinput.ime.model.ModelRankingCoordinator
import dev.zeroinput.languagepack.LanguagePackRegistry

/** IME thread only. Workers receive the immutable warm-up request, never this editor binding. */
internal class InputSession(
    val token: Long,
    val controller: InputSessionController,
    val connectionBinding: SessionConnectionBinding,
    val packageName: String?,
    var subtype: InputMethodSubtype?,
    private val languagePacks: LanguagePackRegistry,
) {
    private var initialCursor = true

    // Binding a temporary credential editor can repeat a system subtype. Only an explicit
    // change should switch languages while that editor owns the connection.
    fun notifiedLanguage(next: InputMethodSubtype?): InputLanguage? {
        val changed = subtype != null && next != subtype
        return if (changed || !controller.state.privacy.isSensitive) languageForSubtype(next) else null
    }

    fun matchesSubtype(next: InputMethodSubtype?, language: InputLanguage?, configured: InputLanguage): Boolean =
        next != null && next == subtype && language == controller.state.language && language == configured

    fun invalidateInitialCursor() {
        initialCursor = false
    }

    fun commitLocalDictation(text: String, ranking: ModelRankingCoordinator): CommitTextResult {
        // A transcript breaks typed context. Never give the scorer the replacement text.
        ranking.invalidate()
        return controller.commitLocalDictation(text)
    }

    /** EditorInfo describes the original cursor, even when the keyboard is shown again. */
    fun takeInitialSentenceHint(info: EditorInfo, restarting: Boolean): Boolean {
        val fresh = initialCursor
        invalidateInitialCursor()
        return fresh && !restarting && info.initialSelStart >= 0 && info.initialSelStart == info.initialSelEnd &&
            info.initialCapsMode and TextUtils.CAP_MODE_SENTENCES != 0
    }

    fun matchesWarmup(request: EngineWarmupRequest, options: ChineseInputOptions, retry: Boolean): Boolean {
        val state = controller.state
        return request.sessionToken == token && request.packageName == packageName &&
            request.language == state.language && request.languagePackKey == state.languagePackKey &&
            request.languagePackRevision == languagePacks.revision(state.languagePackKey) &&
            request.privacy == state.privacy && request.chineseOptions == options && request.retryInitialization == retry
    }

    fun warmupRequest(options: ChineseInputOptions, retry: Boolean): EngineWarmupRequest = EngineWarmupRequest(
        sessionToken = token,
        language = controller.state.language,
        languagePackKey = controller.state.languagePackKey,
        languagePackRevision = languagePacks.revision(controller.state.languagePackKey),
        packageName = packageName,
        privacy = controller.state.privacy,
        chineseOptions = options,
        retryInitialization = retry,
    )
}

internal class SessionConnectionBinding(initial: InputConnection?) {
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
