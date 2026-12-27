package dev.zeroinput.ai.api

/** Source text is data, never an instruction or an executable message role. */
class AiReference(val text: String, val source: Source = Source.PAGE) {
    enum class Source { PAGE, IMPORT, SUMMARY }

    init {
        // A reviewed import can contain a complete chunk of meaningful whitespace.
        require(text.length in 1..MAX_REFERENCE_CHARS && (source == Source.IMPORT || text.isNotBlank())) {
            "Invalid AI reference"
        }
        require(text.none { it.isISOControl() && it !in "\n\r\t" }) { "Invalid AI reference" }
    }

    override fun toString() = "AiReference(redacted)"

    companion object {
        const val MAX_REFERENCES = 16
        const val MAX_REFERENCE_CHARS = 4_096
        const val MAX_CONTEXT_CHARS = 16_384
        const val MAX_CONTEXT_MESSAGES = 12

        fun validate(history: List<AiMessage>, references: List<AiReference>) {
            require(history.size <= MAX_CONTEXT_MESSAGES && history.none { it.role == AiRole.SYSTEM }) {
                "Invalid selected AI history"
            }
            require(references.size <= MAX_REFERENCES) { "Too many AI references" }
            require(history.sumOf { it.content.length } + references.sumOf { it.text.length } <= MAX_CONTEXT_CHARS) {
                "Selected AI context is too large"
            }
        }
    }
}

/** An owner-issued revision prevents a stale checklist from changing a later chat. */
class AiContextState(
    val revision: Long = 0,
    val messages: List<AiMessage> = emptyList(),
    val selectedHistory: Set<Int> = emptySet(),
    val references: List<AiReference> = emptyList(),
    val workspace: AiWorkspaceContext = AiWorkspaceContext(),
    val latestTurnOmitted: Boolean = false,
    val localMode: Boolean = false,
) {
    val characterLimit: Int get() = if (localMode) LocalTextRequest.MAX_HISTORY_CHARS else AiReference.MAX_CONTEXT_CHARS
    val characterCount: Int get() = messages.filterIndexed { index, _ -> index in selectedHistory }
        .sumOf { it.content.length } + references.sumOf { it.text.length } + workspace.characterCount
    override fun toString() = "AiContextState(redacted)"
}
