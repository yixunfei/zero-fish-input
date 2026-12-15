package dev.zeroinput.ime.core

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import org.junit.Assert.*
import org.junit.Test

class DictionaryCommitTest {
    @Test fun spaceCommitsReplacementAndNeverTheHiddenNativeDefault() {
        val page = PersonalSuggestionPage(listOf(PersonalSuggestion("edited", "您好", 99)),
            suppressedDictionaryTexts = setOf("你好"), dictionaryEditsApplied = true)
        assertEquals(listOf("您好"), commit(page, InputCommand.Space))
    }
    @Test fun allDeletedCandidatesFallBackToRawInputForSpaceAndPunctuation() {
        val page = PersonalSuggestionPage(suppressedDictionaryTexts = setOf("你好"), dictionaryEditsApplied = true)
        assertEquals(listOf("nihao", " "), commit(page, InputCommand.Space))
        assertEquals(listOf("nihao", ","), commit(page, InputCommand.Text(",")))
    }
    @Test fun pendingDictionaryEditsCommitRawInputAndSpaceWithoutSelectingUnfilteredCandidates() {
        val page = PersonalSuggestionPage(ready = false, dictionaryEditsApplied = true, editsUnproven = true)
        assertEquals(listOf("nihao", " "), commit(page, InputCommand.Space))
    }

    @Test fun rejectedReplacementStopsTheKeyAndKeepsTheCandidateEditable() {
        val page = PersonalSuggestionPage(listOf(PersonalSuggestion("edited", "您好", 99)),
            suppressedDictionaryTexts = setOf("你好"), dictionaryEditsApplied = true)
        for (command in listOf(InputCommand.LiteralText("。"), InputCommand.PairedText("（", "）"),
            InputCommand.Text(","))) {
            val editor = Connection().apply { accept = false }
            composing(page, editor).use { controller ->
                val before = controller.state.snapshot
                controller.handle(command)
                assertEquals(listOf("您好"), editor.commits)
                assertEquals(before, controller.state.snapshot)
                assertEquals(CommitTextResult.REJECTED, controller.state.directCommitFailure)
                editor.accept = true
                controller.handle(InputCommand.SelectCandidate(0, before.candidates.first().id))
                assertEquals(listOf("您好", "您好"), editor.commits)
                assertFalse(controller.state.snapshot.isComposing)
            }
        }
    }

    @Test fun rejectedRawInputWithAllCandidatesDeletedStopsPunctuation() {
        val page = PersonalSuggestionPage(suppressedDictionaryTexts = setOf("你好"), dictionaryEditsApplied = true)
        val editor = Connection().apply { accept = false }
        composing(page, editor).use { controller ->
            controller.handle(InputCommand.Text(","))
            assertEquals(listOf("nihao"), editor.commits)
            assertEquals("nihao", controller.state.snapshot.rawInput)
        }
    }

    private fun commit(page: PersonalSuggestionPage, command: InputCommand): List<String> {
        val connection = Connection()
        composing(page, connection).use { it.handle(command) }
        return connection.commits
    }

    private fun composing(page: PersonalSuggestionPage, connection: Connection): InputSessionController {
        val store = object : PagedPersonalizationStore {
            override fun suggestionPage(prefix: String, language: InputLanguage, offset: Int, limit: Int) = page
            override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = page.items
            override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
            override fun recordUse(id: String, learningAllowed: Boolean) = Unit
        }
        return InputSessionController(connection, { Engine() }, store).apply {
            start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.CHINESE, PrivacyConfiguration())
            handle(InputCommand.Text("nihao"))
        }
    }

    private class Connection : EditorConnection {
        var accept = true
        val commits = mutableListOf<String>()
        override fun setComposingText(text: String) = Unit
        override fun finishComposingText() = Unit
        override fun commitText(text: String): Boolean { commits += text; return accept }
        override fun deleteBeforeCursor() = Unit
        override fun performEditorAction(actionId: Int) = false
        override fun sendEnterKey() = Unit
    }
    private class Engine : InputEngine {
        override val descriptor = EngineDescriptor("fixture", "Fixture", "1", setOf(InputLanguage.CHINESE))
        override var snapshot = EngineSnapshot.Empty
        override fun start(context: EditorContext) = reset()
        override fun reset(): EngineSnapshot { snapshot = EngineSnapshot.Empty; return snapshot }
        override fun close() = Unit
        override fun changePage(direction: PageDirection) = EngineUpdate(snapshot)
        override fun selectCandidate(index: Int): EngineUpdate { reset(); return EngineUpdate(snapshot, "你好") }
        override fun handle(key: EngineKey): EngineUpdate = when (key) {
            is EngineKey.Character -> if (key.text == ",") EngineUpdate(snapshot, consumed = false) else {
                snapshot = EngineSnapshot(snapshot.rawInput + key.text, snapshot.rawInput + key.text, listOf(Candidate("native", "你好")))
                EngineUpdate(snapshot)
            }
            else -> selectCandidate(0)
        }
    }
}
