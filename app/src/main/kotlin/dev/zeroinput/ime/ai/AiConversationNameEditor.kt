package dev.zeroinput.ime.ai

import dev.zeroinput.ai.api.AiLimits

/** Reuses the isolated keyboard draft while preserving the question in owner-scoped memory. */
internal class AiConversationNameEditor(
    private val draftText: () -> String?,
    private val replaceDraft: (String) -> Boolean,
    private val stopRequest: () -> Unit,
    private val renameConversation: (String, String) -> Unit,
    private val render: (Boolean) -> Unit,
    private val rejected: () -> Unit,
) {
    private var id: String? = null
    private var question: String? = null
    // Stopping output and rendering can synchronously reset the keyboard session.
    private var revision = 0L
    val active: Boolean get() = id != null

    fun start(id: String, title: String) {
        if (active && !finish(restore = true)) return
        val current = ++revision
        val previous = draftText() ?: return
        if (revision != current) return
        stopRequest()
        if (revision != current) return
        if (!replaceDraft(title) || revision != current) return
        question = previous
        this.id = id
        render(true)
    }

    fun save() {
        val target = id ?: return
        val current = revision
        val title = draftText()?.trim() ?: return
        if (revision != current) return
        if (title.isBlank() || title.length > AiLimits.MAX_TITLE_CHARS || title.any(Char::isISOControl)) {
            if (finish(restore = true)) rejected()
            return
        }
        renameConversation(target, title)
        if (revision == current) cancel()
    }

    fun cancel() { finish(restore = true) }

    fun reset() { finish(restore = false) }

    private fun finish(restore: Boolean): Boolean {
        val current = ++revision
        val previous = question
        id = null
        question = null
        render(false)
        if (revision != current) return false
        if (restore && previous != null && !replaceDraft(previous)) return false
        return revision == current
    }
}
