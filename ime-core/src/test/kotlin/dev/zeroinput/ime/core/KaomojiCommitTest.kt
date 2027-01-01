package dev.zeroinput.ime.core

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import org.junit.Assert.*
import org.junit.Test

class KaomojiCommitTest {
    private var custom: String? = "(o_o)"
    private var accept = true
    private var pending = false
    private val attempts = mutableListOf<String>()

    @Test fun spaceCommitsOnlyTheVisibleExpressionAndEnterCommitsTheReading() {
        for (personal in listOf(true, false)) {
            val expected = if (personal) "(o_o)" else "(^_^)"
            for (command in listOf(InputCommand.Space, InputCommand.Enter)) {
                attempts.clear()
                composing(personal).use { controller ->
                    val before = controller.state.snapshot
                    assertEquals(expected, before.candidates[before.highlightedIndex].text)
                    controller.handle(command)
                    assertEquals(listOf(if (command == InputCommand.Space) expected else "vv"), attempts)
                    assertEquals(0, controller.learningFailureCount)
                    assertFalse(controller.state.snapshot.isComposing)
                    assertTrue(controller.state.snapshot.candidates.isEmpty())
                }
            }
        }
    }

    @Test fun delayedPersonalResultsAndDeletionRefreshOnlyChangedRowsInTheCurrentComposition() {
        custom = null
        composing().use { controller ->
            val original = controller.state.snapshot
            custom = "(o_o)"
            controller.refreshKaomojiCandidates()
            assertEquals(custom, controller.state.snapshot.candidates.first().text)
            val published = controller.state
            controller.refreshKaomojiCandidates()
            assertSame(published, controller.state)
            custom = null
            controller.refreshKaomojiCandidates()
            assertEquals(original, controller.state.snapshot)
            controller.updatePrivacy(PrivacyConfiguration(incognitoMode = true))
            val restricted = controller.state
            custom = "(o_o)"
            controller.refreshKaomojiCandidates()
            assertSame(restricted, controller.state)
            assertTrue(attempts.isEmpty())
        }
    }

    @Test fun staleCustomHighlightIsRefreshedWithoutCommittingTheReplacementOrRawInput() {
        composing().use { controller ->
            for (replacement in listOf("(O_O)", null)) {
                custom = replacement
                controller.handle(InputCommand.Space)
                assertTrue(attempts.isEmpty())
                assertEquals("vv", controller.state.snapshot.rawInput)
                assertEquals(replacement ?: "(^_^)", controller.state.snapshot.candidates.first().text)
            }
            controller.handle(InputCommand.Space)
            assertEquals(listOf("(^_^)"), attempts)
        }
    }

    @Test fun punctuationCommitsTheVisibleExpressionWithOrWithoutDictionaryEdits() {
        for (edits in listOf(false, true)) {
            for (command in listOf(InputCommand.Text(","), InputCommand.LiteralText(","))) {
                attempts.clear()
                composing(edits = edits).use { controller ->
                    controller.handle(command)
                    assertEquals(listOf("(o_o)", ","), attempts)
                    assertFalse(controller.state.snapshot.isComposing)
                    assertEquals(0, controller.learningFailureCount)
                }
            }
        }
    }

    @Test fun staleExpressionOrRejectedCommitStopsTheFollowingPunctuation() {
        for (command in listOf(InputCommand.Text(","), InputCommand.LiteralText(","))) {
            attempts.clear()
            accept = true
            custom = "(o_o)"
            composing().use { controller ->
                custom = "(O_O)"
                controller.handle(command)
                assertTrue(attempts.isEmpty())
                assertEquals("(O_O)", controller.state.snapshot.candidates.first().text)
                accept = false
                controller.handle(command)
                assertEquals(listOf("(O_O)"), attempts)
                assertEquals(CommitTextResult.REJECTED, controller.state.directCommitFailure)
                assertEquals("vv", controller.state.snapshot.rawInput)
            }
        }
    }

    @Test fun rejectedSpacePreservesTheReadingAndRechecksTheExpressionOnRetry() {
        composing().use { controller ->
            val before = controller.state.snapshot
            accept = false
            controller.handle(InputCommand.Space)
            assertEquals(listOf("(o_o)"), attempts)
            assertEquals(CommitTextResult.REJECTED, controller.state.directCommitFailure)
            assertEquals(before, controller.state.snapshot)
            accept = true
            custom = null
            controller.handle(InputCommand.Space)
            assertEquals(listOf("(o_o)"), attempts)
            controller.handle(InputCommand.Space)
            assertEquals(listOf("(o_o)", "(^_^)"), attempts)
        }
    }

    @Test fun unresolvedDictionaryEditsKeepThePageHiddenUntilTheHighlightIsSelectable() {
        pending = true
        composing().use { controller ->
            assertTrue(controller.state.snapshot.candidates.isEmpty())
            pending = false
            controller.refreshPersonalization()
            assertEquals("(o_o)", controller.state.snapshot.candidates.first().text)
            controller.handle(InputCommand.Space)
            assertEquals(listOf("(o_o)"), attempts)
        }
    }

    private fun composing(personal: Boolean = true, edits: Boolean = false): InputSessionController {
        val source = KaomojiCandidateSource { input, allowed ->
            buildList {
                if (input == "vv") {
                    if (allowed) custom?.let { add(KaomojiSuggestion("custom:one", it, true)) }
                    add(KaomojiSuggestion("public:one", "(^_^)"))
                }
            }
        }
        val editor = object : EditorConnection {
            override fun setComposingText(text: String) = Unit
            override fun finishComposingText() = Unit
            override fun commitText(text: String): Boolean { attempts += text; return accept }
            override fun deleteBeforeCursor() = Unit
            override fun performEditorAction(actionId: Int) = false
            override fun sendEnterKey() = error("Enter must finish the reading")
        }
        val store = object : PagedPersonalizationStore {
            override fun suggestionPage(prefix: String, language: InputLanguage, offset: Int, limit: Int) =
                PersonalSuggestionPage(ready = !pending, dictionaryEditsApplied = edits || pending, editsUnproven = pending)
            override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
            override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) =
                fail("Expression must not be learned as a conversion")
            override fun recordUse(id: String, learningAllowed: Boolean) = fail("Expression is not a personal phrase")
        }
        return InputSessionController(editor, { NoMatches() }, store, kaomojiCandidates = source,
            learnFromCommittedText = { true }).apply {
            start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.CHINESE,
                PrivacyConfiguration(incognitoMode = !personal))
        }
    }

    private class NoMatches : InputEngine {
        override val descriptor = EngineDescriptor("rime.luna-pinyin", "Rime", "1", setOf(InputLanguage.CHINESE))
        override var snapshot = EngineSnapshot("vv", "vv")
        override fun start(context: EditorContext) = snapshot
        override fun handle(key: EngineKey) = EngineUpdate(snapshot, consumed = false)
        override fun selectCandidate(index: Int) = error("No conversion candidates")
        override fun changePage(direction: PageDirection) = EngineUpdate(snapshot, consumed = false)
        override fun reset(): EngineSnapshot { snapshot = EngineSnapshot.Empty; return snapshot }
        override fun close() = Unit
    }
}
