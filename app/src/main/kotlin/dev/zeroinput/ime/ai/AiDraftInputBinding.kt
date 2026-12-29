package dev.zeroinput.ime.ai

import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.input.LocalDraftInput
import dev.zeroinput.ime.ui.KeyboardAction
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
        view.onAiDraftChanged = { action ->
            target(view, device = false, caret = action as? KeyboardAction.MoveDraftCaret)?.handle(action)
        }
        view.onAiDeviceAgentDraftChanged = { action -> target(view, device = true)?.handle(action) }
        view.onAiCandidateSelected = { index, id -> command(view, InputCommand.SelectCandidate(index, id)) }
        view.onAiCandidatePageChanged = { command(view, InputCommand.ChangeCandidatePage(it)) }
    }

    fun bindHistory(view: ZeroInputView, workbench: AiWorkbenchController, names: AiConversationNameEditor,
        invalidatePages: () -> Unit, clearAttachments: () -> Unit) {
        // A failed load leaves the question available for a retry. A later edit always wins.
        fun retireSources() {
            if (names.active) names.cancel()
            invalidatePages()
            clearAttachments()
        }
        view.onAiConversationsRequested = { workbench.refreshConversations() }
        view.onAiConversationSelected = { id ->
            val previousDraft = chat.editRevision.takeIf { workbench.canSubmit }
            workbench.selectConversation(id, onLoaded = {
                if (chat.editRevision == previousDraft) chat.clear()
            }, onStarted = ::retireSources)
        }
        view.onAiConversationDeleted = { workbench.deleteConversation(it) { names.cancel(); invalidatePages() } }
        view.onAiNewConversation = {
            syncPrivacy()
            val previousDraft = chat.editRevision.takeIf { workbench.canSubmit }
            if (allowed(view)) workbench.newConversation {
                retireSources()
                if (chat.editRevision == previousDraft) chat.clear()
                view.startAiChatDraft()
            }
        }
    }

    fun openChat(view: ZeroInputView, language: InputLanguage, options: ChineseInputOptions,
        transfer: ((String) -> Boolean) -> Boolean): Boolean {
        task.close()
        view.setAiDeviceAgentMode(false)
        chat.start(language, options)
        val revision = chat.sessionRevision ?: return false
        val accepted = transfer(chat::appendPreedit)
        // A restarted editor can already own a new draft when the old transfer returns.
        if (chat.sessionRevision != revision || view.isAiDeviceAgentMode) return false
        if (accepted && allowed(view)) return true
        chat.clear()
        view.returnToKeyboard()
        return false
    }

    fun command(view: ZeroInputView, command: InputCommand) {
        target(view, view.isAiDeviceAgentMode)?.command(command)
    }

    fun clearComposition(view: ZeroInputView): Boolean {
        // A revoked hold must not fall through into repeated backspace on a new draft.
        val draft = target(view, view.isAiDeviceAgentMode, stopOutput = false) ?: return true
        return draft.clearComposition()
    }

    private fun target(view: ZeroInputView, device: Boolean, stopOutput: Boolean = true,
        caret: KeyboardAction.MoveDraftCaret? = null): LocalDraftInput? {
        if (!view.isAiEditing || view.isAiDeviceAgentMode != device) return null
        val draft = if (device) task else chat
        val revision = draft.sessionRevision ?: return null
        fun current() = draft.sessionRevision == revision && view.isAiEditing &&
            view.isAiDeviceAgentMode == device && allowed(view)
        syncPrivacy()
        if (!current()) return null
        if (caret != null && !draft.canMoveCaret(caret)) return null
        if (!device && stopOutput) {
            stopChat()
            if (!current()) return null
        }
        return draft
    }
}
