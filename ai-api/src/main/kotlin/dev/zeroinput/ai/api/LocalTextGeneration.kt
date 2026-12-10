package dev.zeroinput.ai.api

/** The complete text-generation input. Local models receive only a draft and selected chat turns. */
class LocalTextRequest(
    val modelId: String,
    val action: AiAction,
    val draft: String,
    history: List<AiMessage> = emptyList(),
) {
    val history = history.toList()

    init {
        require(modelId.matches(Regex("[a-z0-9][a-z0-9-]{0,47}")))
        require(action in SUPPORTED_ACTIONS)
        require(draft.isNotBlank() && draft.length <= MAX_DRAFT_CHARS && '\u0000' !in draft)
        require(this.history.size <= MAX_TURNS && this.history.sumOf { it.content.length } <= MAX_HISTORY_CHARS)
        require(this.history.all { it.role != AiRole.SYSTEM && '\u0000' !in it.content })
    }

    override fun toString() = "LocalTextRequest(redacted)"

    companion object {
        val SUPPORTED_ACTIONS = setOf(AiAction.ASK, AiAction.POLISH, AiAction.REWRITE)
        const val MAX_DRAFT_CHARS = 4096
        private const val MAX_HISTORY_CHARS = 4096
        private const val MAX_TURNS = 12
    }
}

interface LocalTextGenerator {
    /** Starts one bounded CPU task. The caller owns foreground and editor authorization. */
    fun generate(request: LocalTextRequest, listener: (AiStreamEvent) -> Unit): AiRequestHandle
}
