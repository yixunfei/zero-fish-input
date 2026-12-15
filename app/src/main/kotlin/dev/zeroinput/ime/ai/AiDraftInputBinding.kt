package dev.zeroinput.ime.ai

import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.input.LocalDraftInput
import dev.zeroinput.ime.ui.ZeroInputView

/** Chat and device tasks share a keyboard, but never a conversion session. */
internal class AiDraftInputBinding(
    private val chat: LocalDraftInput,
    private val task: LocalDraftInput,
    private val syncPrivacy: () -> Unit,
    private val allowed: (ZeroInputView) -> Boolean,
    private val stopChat: () -> Unit,
) {
    fun bind(view: ZeroInputView) {
        view.onAiDraftChanged = { action -> target(view, device = false)?.handle(action) }
        view.onAiDeviceAgentDraftChanged = { action -> target(view, device = true)?.handle(action) }
        view.onAiCandidateSelected = { index, id -> command(view, InputCommand.SelectCandidate(index, id)) }
        view.onAiCandidatePageChanged = { command(view, InputCommand.ChangeCandidatePage(it)) }
    }

    fun command(view: ZeroInputView, command: InputCommand) {
        target(view, view.isAiDeviceAgentMode)?.command(command)
    }

    fun clearComposition(view: ZeroInputView): Boolean {
        // A revoked hold must not fall through into repeated backspace on a new draft.
        val draft = target(view, view.isAiDeviceAgentMode, stopOutput = false) ?: return true
        return draft.clearComposition()
    }

    private fun target(view: ZeroInputView, device: Boolean, stopOutput: Boolean = true): LocalDraftInput? {
        if (!view.isAiEditing || view.isAiDeviceAgentMode != device) return null
        val draft = if (device) task else chat
        val revision = draft.sessionRevision ?: return null
        fun current() = draft.sessionRevision == revision && view.isAiEditing &&
            view.isAiDeviceAgentMode == device && allowed(view)
        syncPrivacy()
        if (!current()) return null
        if (!device && stopOutput) {
            stopChat()
            if (!current()) return null
        }
        return draft
    }
}
