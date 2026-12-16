package dev.zeroinput.ime.expressions

import dev.zeroinput.ime.ui.PersonalExpressionsUi
import dev.zeroinput.userdata.PersonalExpressionSnapshot

/** IME thread only. Library edits and history clears invalidate different parts of a panel. */
internal class ExpressionPanelCache(
    private val libraryRevision: () -> Long,
    private val historyRevision: () -> Long,
) {
    private var libraryVersion: Long? = null
    private var historyVersion: Long? = null
    private var library = PersonalExpressionsUi()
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

    fun publish(snapshot: PersonalExpressionSnapshot?, revision: Long, entries: List<String>) {
        if (snapshot != null && snapshot.revision == libraryRevision()) {
            libraryVersion = snapshot.revision
            library = snapshot.data.presentation()
        } else clearLibrary()
        if (revision == historyRevision()) {
            historyVersion = revision
            history = entries
        } else clearHistory()
    }

    fun clearLibrary() {
        libraryVersion = null
        library = PersonalExpressionsUi()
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
