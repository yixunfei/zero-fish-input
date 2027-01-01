package dev.zeroinput.ime

import android.content.Intent
import android.os.Handler
import dev.zeroinput.ime.FeatureSetupPrompts.Target
import dev.zeroinput.ime.ai.AiEditorPolicy
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.localmodel.LocalImeDictation
import dev.zeroinput.ime.ui.ZeroInputView

/** Setup gestures must never grant access to a model, the microphone or the current editor. */
internal class KeyboardFeatureAccess(
    private val graph: () -> AppGraph,
    private val handler: Handler,
    private val panel: () -> ZeroInputView?,
    private val boundSession: (ZeroInputView) -> InputSession?,
    private val interaction: () -> Long,
    private val unlocked: () -> Boolean,
    private val dictationEligible: () -> Boolean,
    private val notify: (Int) -> Unit,
    private val navigate: (Intent) -> Unit,
) {
    val prompts = FeatureSetupPrompts()
    private var dictation: LocalImeDictation? = null
    val dictationAllowed get() = dictationEligible() && graph().settings.localDictationEnabled &&
        graph().localModels.isSpeechInstalled(graph().settings.dictationModelId)

    fun bind(view: ZeroInputView, begin: () -> Unit) {
        view.onDisabledAiRequested = { show(view, Target.AI) }
        view.onHandwritingResourcesRequested = { show(view, Target.HANDWRITING) }
        view.onDictationPress = {
            if (view === panel() && view.dictationSurfaceAvailable) {
                if (dictationAllowed) begin()
                else if (BuildConfig.LITE_RESOURCES) show(view, Target.DICTATION)
            }
        }
        view.onDictationRelease = { released ->
            if (view === panel()) {
                if (released) dictation?.release() else cancel()
            }
        }
    }

    fun renderAi(view: ZeroInputView) {
        view.renderAiFeatureEnabled(graph().aiConfigurationSnapshot()?.enabled == true)
    }

    fun renderDictation(view: ZeroInputView) {
        val allowed = dictationAllowed
        if (!allowed) cancel() else graph().localModels.prepareSpeech(graph().settings.dictationModelId)
        // In the lite build an unavailable hold offers setup only. Begin checks eligibility again.
        view.renderDictationAvailability(allowed || BuildConfig.LITE_RESOURCES && dictationEligible())
    }

    fun handwritingMissing(view: ZeroInputView) {
        view.renderHandwritingFailure(resourceUnavailable = true)
        if (BuildConfig.LITE_RESOURCES) show(view, Target.HANDWRITING)
    }

    private fun show(view: ZeroInputView, target: Target, runtimeFailure: Boolean = false) {
        val token = boundSession(view)?.token ?: return
        val revision = interaction()
        val resources = graph().publicResources.revision
        fun current(): Boolean {
            val session = boundSession(view) ?: return false
            val state = session.controller.state
            if (session.token != token || interaction() != revision || !unlocked() || state.privacy.isSensitive ||
                view.isPrivateDraftOpen || view.isTextStegoOpen || state.commitFailure != null) return false
            return when (target) {
                Target.AI -> AiEditorPolicy.allows(state.privacy) && graph().aiConfigurationSnapshot()?.enabled != true
                Target.HANDWRITING -> view.isHandwritingOpen && resources == graph().publicResources.revision
                Target.DICTATION -> view.dictationSurfaceAvailable && dictationEligible() && (runtimeFailure || !dictationAllowed)
            }
        }
        prompts.show(view, target, ::current, navigate)
    }

    fun begin(view: ZeroInputView, current: () -> Boolean, commit: (String) -> CommitTextResult) {
        val engine = dictation ?: LocalImeDictation(view.context.applicationContext, graph().localModels, handler,
            ::renderProgress).also { dictation = it }
        val modelId = graph().settings.dictationModelId
        engine.begin({ current() && graph().settings.dictationModelId == modelId }, modelId, commit)
    }

    fun cancel() { dictation?.cancel() }

    private fun renderProgress(state: LocalImeDictation.State, seconds: Int) {
        val view = panel() ?: return
        view.renderDictationProgress(seconds.takeIf { state == LocalImeDictation.State.RECORDING },
            transcribing = state == LocalImeDictation.State.TRANSCRIBING,
            preparing = state == LocalImeDictation.State.PREPARING,
            loading = state == LocalImeDictation.State.LOADING)
        when (state) {
            LocalImeDictation.State.NO_SPEECH -> notify(R.string.local_dictation_no_speech)
            LocalImeDictation.State.TOO_LONG -> notify(R.string.local_dictation_timed_out)
            LocalImeDictation.State.BUSY -> notify(R.string.local_dictation_busy)
            LocalImeDictation.State.MODEL_UNAVAILABLE -> if (BuildConfig.LITE_RESOURCES)
                show(view, Target.DICTATION, runtimeFailure = true) else notify(R.string.local_dictation_model_unavailable)
            LocalImeDictation.State.UNAVAILABLE -> notify(R.string.local_dictation_unavailable)
            LocalImeDictation.State.COMMIT_REJECTED -> notify(R.string.local_dictation_commit_rejected)
            LocalImeDictation.State.COMMIT_UNCERTAIN -> notify(R.string.local_dictation_commit_uncertain)
            LocalImeDictation.State.LOW_MEMORY -> notify(R.string.local_dictation_low_memory)
            else -> Unit
        }
    }
}
