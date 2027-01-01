package dev.zeroinput.ime.expressions

import dev.zeroinput.ime.ui.EmojiEntry
import dev.zeroinput.ime.ui.PersonalExpressionsUi
import dev.zeroinput.userdata.PersonalExpression
import dev.zeroinput.userdata.PersonalExpressionSnapshot

/** IME thread only. Library edits and history clears invalidate different parts of a panel. */
internal class ExpressionPanelCache(
    private val libraryRevision: () -> Long,
    private val historyRevision: () -> Long,
) {
    private var libraryVersion: Long? = null
    private var historyVersion: Long? = null
    private var library = PersonalExpressionsUi()
    private var originals = emptyList<PersonalExpression>()
    private var history = emptyList<String>()

    val personal: PersonalExpressionsUi
        get() {
            if (libraryVersion != null && libraryVersion != libraryRevision()) clearLibrary()
            return library
        }

    val recent: List<String>
        get() {
            if (historyVersion != null && historyVersion != historyRevision()) clearHistory()
            return history
        }

    // Presentation preserves order but collapses unknown group names into Other.
    fun displayed(entry: EmojiEntry): PersonalExpression? {
        val index = personal.custom.indexOf(entry)
        return originals.getOrNull(index)
    }

    fun publish(snapshot: PersonalExpressionSnapshot?, revision: Long, entries: List<String>) {
        if (snapshot != null && snapshot.revision == libraryRevision()) {
            libraryVersion = snapshot.revision
            library = snapshot.data.presentation()
            originals = snapshot.data.custom.toList()
        } else clearLibrary()
        if (revision == historyRevision()) {
            historyVersion = revision
            history = entries
        } else clearHistory()
    }

    fun clearLibrary() {
        libraryVersion = null
        library = PersonalExpressionsUi()
        originals = emptyList()
    }

    private fun clearHistory() {
        historyVersion = null
        history = emptyList()
    }

    fun clear() {
        clearLibrary()
        clearHistory()
    }
}
