package dev.zeroinput.ime.core

import dev.zeroinput.engine.api.PageDirection
import dev.zeroinput.engine.api.CompositionSelection

sealed interface InputCommand {
    data class Text(val value: String, val capsLock: Boolean = false) : InputCommand

    /** A symbol key is literal unless the active engine matches a continuation of its current code. */
    data class LiteralText(val value: String, val mayExtendPinyin: Boolean = false) : InputCommand

    /** Inserts an opening/closing pair and places the cursor between them when supported. */
    data class PairedText(val opening: String, val closing: String) : InputCommand

    data object Backspace : InputCommand

    data object Space : InputCommand

    data object Enter : InputCommand

    data object ReconvertLast : InputCommand

    data object UndoSelection : InputCommand
    data object InsertPinyinSeparator : InputCommand
    data object SelectSyllable : InputCommand

    /** Rejects a gesture from a composition replaced since touch-down. */
    data class SelectComposition(val selection: CompositionSelection, val expectedInput: String) : InputCommand

    data class SelectCandidate(val visibleIndex: Int, val candidateId: String? = null) : InputCommand

    data class SelectReading(val index: Int) : InputCommand

    data class ChangeCandidatePage(val direction: PageDirection) : InputCommand
}
