package dev.zeroinput.ime.ai

import dev.zeroinput.ai.api.*

/** Owner-thread selection; stored messages and their network projection are independent. */
internal class AiContextSelection {
    var state = AiContextState()
        private set

    fun reset(messages: List<AiMessage> = emptyList(), includeRecent: Boolean = false, localMode: Boolean = state.localMode) {
        state = AiContextState(state.revision + 1, messages.toList(), localMode = localMode)
        if (includeRecent) recent(state.revision)
    }

    fun history(): List<AiMessage> = state.messages.filterIndexed { index, _ -> index in state.selectedHistory }

    fun include(revision: Long, index: Int, included: Boolean): Boolean {
        if (revision != state.revision || index !in state.messages.indices) return false
        val selected = if (included) state.selectedHistory + index else state.selectedHistory - index
        return replace(selected, state.references)
    }

    fun recent(revision: Long): Boolean {
        if (revision != state.revision) return false
        var remaining = state.characterLimit - state.references.sumOf { it.text.length } - state.workspace.characterCount
        var count = 0
        val indices = linkedSetOf<Int>()
        for (index in state.messages.indices.reversed()) {
            val message = state.messages[index]
            if (message.role == AiRole.SYSTEM) continue
            if (count == AiReference.MAX_CONTEXT_MESSAGES || remaining < message.content.length) break
            remaining -= message.content.length
            indices += index
            count++
        }
        return replace(indices, state.references, autoSelectRecent = true)
    }

    fun add(revision: Long, values: List<AiReference>): Boolean {
        if (revision != state.revision) return false
        val pages = hashSetOf<String>()
        val combined = (state.references + values).filter { it.source != AiReference.Source.PAGE || pages.add(it.text) }
        return replace(state.selectedHistory, combined)
    }

    fun remove(revision: Long, index: Int): Boolean {
        if (revision != state.revision || index !in state.references.indices) return false
        return replace(state.selectedHistory, state.references.filterIndexed { i, _ -> i != index })
    }

    fun clear(revision: Long): Boolean {
        if (revision != state.revision) return false
        state = AiContextState(state.revision + 1, state.messages, localMode = state.localMode)
        return true
    }

    fun workspace(revision: Long, value: AiWorkspaceContext): Boolean {
        if (state.localMode || revision != state.revision || runCatching { value.validate(history(), state.references) }.isFailure) return false
        state = AiContextState(state.revision + 1, state.messages, state.selectedHistory, state.references, value, state.latestTurnOmitted)
        return true
    }

    fun compact(proposal: AiCompactionProposal): Boolean {
        if (proposal.revision != state.revision) return false
        val input = runCatching { AiCompactionInput(state) }.getOrNull() ?: return false
        val references = state.references.filterNot { it.source == AiReference.Source.SUMMARY } +
            AiReference(proposal.summary, AiReference.Source.SUMMARY)
        return replace(state.selectedHistory - input.indices, references)
    }

    fun restore(revision: Long, previous: AiContextState): Boolean {
        if (state.localMode || previous.localMode || revision != state.revision || previous.messages != state.messages) return false
        state = AiContextState(state.revision + 1, previous.messages, previous.selectedHistory, previous.references, previous.workspace, previous.latestTurnOmitted)
        return true
    }

    fun clearPages(): Boolean {
        if (state.references.none { it.source == AiReference.Source.PAGE }) return false
        return replace(state.selectedHistory, state.references.filter { it.source != AiReference.Source.PAGE })
    }

    /** Preserve explicitly selected history when the bounded stored transcript drops its oldest turns. */
    fun append(messages: List<AiMessage>, dropped: Int) {
        val previous = state.selectedHistory.mapNotNull { (it - dropped).takeIf { index -> index in messages.indices } }.toSet()
        val pair = if (messages.size >= 2) setOf(messages.lastIndex - 1, messages.lastIndex) else emptySet()
        val selected = previous + pair
        val history = messages.filterIndexed { index, _ -> index in selected }
        val fits = fitsContext(history, state.references)
        state = AiContextState(state.revision + 1, messages.toList(), if (fits) selected else previous,
            state.references, state.workspace, latestTurnOmitted = !fits, localMode = state.localMode)
    }

    private fun fitsContext(history: List<AiMessage>, references: List<AiReference>): Boolean {
        if (state.localMode && (references.isNotEmpty() || history.sumOf { it.content.length } > state.characterLimit)) return false
        return runCatching { state.workspace.validate(history, references) }.isSuccess
    }

    private fun latestTurnMissing(selected: Set<Int>): Boolean {
        val answer = state.messages.indexOfLast { it.role != AiRole.SYSTEM }
        if (answer < 1 || state.messages[answer].role != AiRole.ASSISTANT) return false
        val question = (answer - 1 downTo 0).firstOrNull { state.messages[it].role != AiRole.SYSTEM } ?: return false
        return state.messages[question].role == AiRole.USER && (question !in selected || answer !in selected)
    }

    private fun replace(selected: Set<Int>, references: List<AiReference>, autoSelectRecent: Boolean = false): Boolean {
        val history = state.messages.filterIndexed { index, _ -> index in selected }
        if (!fitsContext(history, references)) return false
        state = AiContextState(state.revision + 1, state.messages, selected.toSet(), references.toList(), state.workspace,
            latestTurnOmitted = (autoSelectRecent || state.latestTurnOmitted) && latestTurnMissing(selected),
            localMode = state.localMode)
        return true
    }
}
