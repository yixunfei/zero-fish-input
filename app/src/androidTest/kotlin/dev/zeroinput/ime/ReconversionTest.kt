package dev.zeroinput.ime

import android.text.InputType
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.core.*
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import dev.zeroinput.ime.input.AndroidEditorConnection
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ReconversionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun spaceReplacesAnUnmatchedReadingWithItsHighlightedExpression() = withKaomoji("vv") { controller, editor ->
        val snapshot = controller.state.snapshot
        assertEquals("vv", snapshot.rawInput)
        assertEquals("(^_^)", snapshot.candidates.single().text)
        controller.handle(InputCommand.Space)
        assertEquals("前缀(^_^)后缀", editor.text.toString())
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
        assertFalse(controller.state.snapshot.isComposing)
    }

    @Test fun enterKeepsTheReadingWhenOnlyAnExpressionIsOffered() = withKaomoji("vv") { controller, editor ->
        assertEquals("(^_^)", controller.state.snapshot.candidates.single().text)
        controller.handle(InputCommand.Enter)
        assertEquals("前缀vv后缀", editor.text.toString())
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
    }

    @Test fun spaceStillCommitsTheHighlightedWordAheadOfAnExpression() = withKaomoji("nihao") { controller, editor ->
        val snapshot = controller.state.snapshot
        assertEquals("你好", snapshot.candidates[snapshot.highlightedIndex].text)
        assertEquals("(^_^)", snapshot.candidates.last().text)
        controller.handle(InputCommand.Space)
        assertEquals("前缀你好后缀", editor.text.toString())
    }

    @Test fun wholeReadingKaomojiCanReplaceAPartiallyChosenPhraseBetweenWords() = withKaomoji("nihao") { controller, editor ->
        controller.handle(InputCommand.SelectSyllable)
        val first = controller.state.snapshot.candidates.indexOfFirst { it.text == "你" }
        assertTrue(first >= 0)
        controller.handle(InputCommand.SelectCandidate(first))
        val partial = controller.state.snapshot
        assertTrue(partial.canUndoSelection)
        assertTrue(partial.composition.startsWith("你"))
        assertEquals("好", partial.candidates[partial.highlightedIndex].text)
        val expression = partial.candidates.last()
        assertEquals("(^_^)", expression.text)
        controller.handle(InputCommand.SelectCandidate(partial.candidates.lastIndex, expression.id))
        assertEquals("前缀(^_^)后缀", editor.text.toString())
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
        assertFalse(controller.state.snapshot.isComposing)
        assertFalse(controller.state.canReconvert)
    }

    @Test fun punctuationPreservesTheChosenSegmentWhileDictionaryEditsArePending() {
        var pending = false
        val store = object : PagedPersonalizationStore, PersonalizationStore by EmptyPersonalization {
            override fun suggestionPage(prefix: String, language: InputLanguage, offset: Int, limit: Int) =
                PersonalSuggestionPage(ready = !pending, dictionaryEditsApplied = pending, editsUnproven = pending)
        }
        withNativeReading("nihao", store, KaomojiCandidateSource.Empty) { controller, editor ->
            controller.handle(InputCommand.SelectSyllable)
            val first = controller.state.snapshot.candidates.indexOfFirst { it.text == "你" }
            assertTrue(first >= 0)
            controller.handle(InputCommand.SelectCandidate(first))
            assertTrue(controller.state.snapshot.canUndoSelection)
            pending = true
            controller.refreshPersonalization()
            assertTrue(controller.state.snapshot.candidates.isEmpty())
            controller.handle(InputCommand.Text(","))
            assertEquals("前缀你hao，后缀", editor.text.toString())
            assertEquals(7, editor.selectionStart)
            assertEquals(7, editor.selectionEnd)
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
            assertFalse(controller.state.snapshot.isComposing)
        }
    }

    @Test fun deferredNativePageKeepsTheAndroidPreeditAndEarlierHighlightSelectable() {
        var visiblePreedit = ""
        var deferred = false
        fun deferSecondRequest(native: InputEngine) = object : InputEngine by native {
            var requests = 0
            override fun changePage(direction: PageDirection): EngineUpdate {
                if (direction == PageDirection.NEXT && ++requests == 2) {
                    // Model a no-op during related-reading preparation with page-specific spacing.
                    deferred = true
                    val alternate = if (visiblePreedit == "ni hao") "nihao" else "ni hao"
                    return EngineUpdate(snapshot.copy(composition = alternate), consumed = false)
                }
                return native.changePage(direction)
            }
        }
        withNativeReading("nihao", EmptyPersonalization, KaomojiCandidateSource.Empty, ::deferSecondRequest) { input, editor ->
            val next = InputCommand.ChangeCandidatePage(PageDirection.NEXT)
            val first = input.state.snapshot
            input.handle(next)
            val visible = input.state.snapshot
            assertTrue(visible.candidates.size > first.candidates.size)
            assertTrue(visible.hasNextPage)
            assertEquals("你好", visible.candidates[visible.highlightedIndex].text)
            val before = editor.text.toString()
            visiblePreedit = visible.composition
            input.handle(next)
            assertTrue(deferred)
            input.refreshPersonalization()
            assertEquals(before, editor.text.toString())
            assertEquals(visible, input.state.snapshot)
            assertEquals(2, BaseInputConnection.getComposingSpanStart(editor.text))
            input.handle(InputCommand.Space)
            assertEquals("前缀你好后缀", editor.text.toString())
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
        }
    }

    @Test fun deferredReturnToTheHighlightedNativeWordDoesNotReplaceItWithTheLastPage() {
        var deferred = false
        fun deferReturn(native: InputEngine) = object : InputEngine by native {
            override fun changePage(direction: PageDirection): EngineUpdate {
                if (direction == PageDirection.PREVIOUS && !deferred) {
                    deferred = true
                    return EngineUpdate(snapshot, consumed = false)
                }
                return native.changePage(direction)
            }
        }
        withNativeReading("nihao", EmptyPersonalization, KaomojiCandidateSource.Empty, ::deferReturn) { input, editor ->
            val first = input.state.snapshot
            input.handle(InputCommand.ChangeCandidatePage(PageDirection.NEXT))
            val visible = input.state.snapshot
            assertTrue(visible.candidates.size > first.candidates.size)
            assertEquals("你好", visible.candidates[visible.highlightedIndex].text)
            val before = editor.text.toString()
            input.handle(InputCommand.LiteralText("。"))
            assertTrue(deferred)
            assertEquals(before, editor.text.toString())
            assertEquals(2, BaseInputConnection.getComposingSpanStart(editor.text))
            assertTrue("A deferred return must preserve the visible window", visible == input.state.snapshot)
            input.handle(InputCommand.Space)
            assertEquals("前缀你好后缀", editor.text.toString())
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
        }
    }

    private fun withKaomoji(reading: String, check: (InputSessionController, EditText) -> Unit) {
        val expressions = KaomojiCandidateSource { input, _ ->
            if (input == reading) listOf(KaomojiSuggestion("public:hello", "(^_^)")) else emptyList()
        }
        withNativeReading(reading, EmptyPersonalization, expressions, check = check)
    }

    private fun withNativeReading(
        reading: String,
        store: PersonalizationStore,
        expressions: KaomojiCandidateSource,
        wrapEngine: (InputEngine) -> InputEngine = { it },
        check: (InputSessionController, EditText) -> Unit,
    ) {
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        val engine = graph.engineExecutor.submit<InputEngine> {
            check(graph.rime.warmUp())
            checkNotNull(graph.rime.createNativeOrNull())
        }.get(60, TimeUnit.SECONDS)
        onMain {
            val editor = editor("前缀后缀").apply { setSelection(2) }
            val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
            val connection = checkNotNull(editor.onCreateInputConnection(info))
            val adapter = AndroidEditorConnection(2, 2) { connection }
            InputSessionController(adapter, { wrapEngine(engine) }, store, kaomojiCandidates = expressions).use { controller ->
                controller.start(info, InputLanguage.CHINESE, PrivacyConfiguration())
                reading.forEach { controller.handle(InputCommand.Text(it.toString())) }
                check(controller, editor)
            }
        }
    }

    @Test fun unexpectedCommitDuringRestoreCannotReplaceTheLastWordOrAdjacentText() {
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        val native = graph.engineExecutor.submit<InputEngine> {
            check(graph.rime.warmUp())
            checkNotNull(graph.rime.createNativeOrNull())
        }.get(60, TimeUnit.SECONDS)
        val editing = native as CompositionEditingEngine
        val engine = object : InputEngine by native, CompositionEditingEngine by editing {
            override fun restoreComposition(input: String) =
                editing.restoreComposition(input).copy(committedText = "多余")
        }
        onMain {
            val editor = editor("前缀后缀").apply { setSelection(2) }
            val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
            val connection = checkNotNull(editor.onCreateInputConnection(info))
            val adapter = AndroidEditorConnection(2, 2) { connection }
            InputSessionController(adapter, { engine }, EmptyPersonalization).use { controller ->
                controller.start(info, InputLanguage.CHINESE, PrivacyConfiguration())
                "nihao".forEach { controller.handle(InputCommand.Text(it.toString())) }
                controller.handle(InputCommand.Space)
                adapter.updateSelection(editor.selectionStart, editor.selectionEnd)
                assertTrue(controller.state.canReconvert)
                assertEquals("前缀你好后缀", editor.text.toString())
                controller.handle(InputCommand.ReconvertLast)
                assertEquals("前缀你好后缀", editor.text.toString())
                assertEquals(4, editor.selectionStart)
                assertEquals(4, editor.selectionEnd)
                assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
                assertFalse(controller.state.canReconvert)
                assertFalse(controller.state.snapshot.isComposing)
            }
        }
    }

    @Test fun failedRangeBackspaceReplacesOnlyThePreeditBetweenSurroundingWords() =
        verifyFailedCursorEdit(CompositionSelection(4, 1), InputCommand.Backspace, "cun")

    @Test fun failedRangeReplacementPreservesTheSuffixAndSurroundingWords() =
        verifyFailedCursorEdit(CompositionSelection(3, 1), InputCommand.Text("e"), "cexun")

    @Test fun failedSeparatorInsertionPreservesTheSuffixAndSurroundingWords() =
        verifyFailedCursorEdit(CompositionSelection(3), InputCommand.InsertPinyinSeparator, "cha'xun")

    private fun verifyFailedCursorEdit(range: CompositionSelection, command: InputCommand, expected: String) {
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        val native = graph.engineExecutor.submit<InputEngine> {
            check(graph.rime.warmUp())
            checkNotNull(graph.rime.createNativeOrNull())
        }.get(60, TimeUnit.SECONDS)
        val engine = object : InputEngine by native, CompositionCursorEngine by (native as CompositionCursorEngine) {
            override fun handle(key: EngineKey): EngineUpdate {
                if (native.snapshot.rawInput == "chaxun" && native.snapshot.selection == range) {
                    throw UnsatisfiedLinkError()
                }
                return native.handle(key)
            }
        }
        onMain {
            val editor = editor("前缀后缀").apply { setSelection(2) }
            val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
            val connection = checkNotNull(editor.onCreateInputConnection(info))
            val adapter = AndroidEditorConnection(2, 2) { connection }
            InputSessionController(adapter, { engine }, EmptyPersonalization).use { controller ->
                controller.start(info, InputLanguage.CHINESE, PrivacyConfiguration(learningEnabled = false))
                "chaxun".forEach { controller.handle(InputCommand.Text(it.toString())) }
                controller.handle(InputCommand.SelectComposition(range, "chaxun"))
                assertEquals(range, controller.state.snapshot.selection)
                controller.handle(command)
                assertEquals("前缀" + expected + "后缀", editor.text.toString())
                assertEquals(2 + expected.length, editor.selectionStart)
                assertEquals(2 + expected.length, editor.selectionEnd)
                assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
                assertFalse(controller.state.snapshot.isComposing)
            }
        }
    }

    @Test fun pairedSymbolsAfterPagingReplaceOnlyThePreeditAndKeepTheCaretInside() {
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        val engine = graph.engineExecutor.submit<InputEngine> {
            check(graph.rime.warmUp())
            checkNotNull(graph.rime.createNativeOrNull(ChineseInputOptions(candidatePageSize = 5)))
        }.get(300, TimeUnit.SECONDS)
        onMain {
            val editor = editor("前缀后缀").apply { setSelection(2) }
            val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
            val connection = checkNotNull(editor.onCreateInputConnection(info))
            val adapter = AndroidEditorConnection(2, 2) { connection }
            InputSessionController(adapter, { engine }, EmptyPersonalization).use { controller ->
                controller.start(info, InputLanguage.CHINESE, PrivacyConfiguration(learningEnabled = false))
                "nihao".forEach { controller.handle(InputCommand.Text(it.toString())) }
                val first = controller.state.snapshot
                controller.handle(InputCommand.ChangeCandidatePage(PageDirection.NEXT))
                val visible = controller.state.snapshot
                assertTrue(visible.candidates.size > first.candidates.size)
                assertEquals("你好", visible.candidates[visible.highlightedIndex].text)
                controller.handle(InputCommand.PairedText("（", "）"))
                assertEquals("前缀你好（）后缀", editor.text.toString())
                assertEquals(5, editor.selectionStart)
                assertEquals(5, editor.selectionEnd)
                assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
                assertTrue(controller.state.snapshot.candidates.isEmpty())
            }
        }
    }

    @Test fun nativeCommitCanBeReopenedAndReselectedWithoutDuplicatingOrDeletingSurroundingText() {
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        val engine = graph.engineExecutor.submit<InputEngine> {
            check(graph.rime.warmUp())
            checkNotNull(graph.rime.createNativeOrNull())
        }.get(60, TimeUnit.SECONDS)
        onMain {
            val editor = editor("前缀")
            val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
            val connection = checkNotNull(editor.onCreateInputConnection(info))
            val adapter = AndroidEditorConnection(2, 2) { connection }
            val controller = InputSessionController(adapter, { engine }, EmptyPersonalization)
            controller.start(info, InputLanguage.CHINESE, PrivacyConfiguration())
            try {
                "nihao".forEach { controller.handle(InputCommand.Text(it.toString())) }
                controller.handle(InputCommand.SelectCandidate(controller.state.snapshot.candidates.indexOfFirst { it.text == "你好" }))
                adapter.updateSelection(editor.selectionStart, editor.selectionEnd)
                assertEquals("前缀你好", editor.text.toString())
                assertTrue(controller.state.canReconvert)
                controller.handle(InputCommand.ReconvertLast)
                assertTrue(controller.state.snapshot.isComposing)
                assertEquals(2, BaseInputConnection.getComposingSpanStart(editor.text))
                controller.handle(InputCommand.SelectSyllable)
                controller.handle(InputCommand.SelectCandidate(controller.state.snapshot.candidates.indexOfFirst { it.text == "你" }))
                controller.handle(InputCommand.SelectCandidate(controller.state.snapshot.candidates.indexOfFirst { it.text == "好" }))
                assertEquals("前缀你好", editor.text.toString())
                assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
            } finally { controller.close() }
        }
    }

    @Test fun backspaceUndoesInterleavedSegmentsAndTypingInReverseOrder() {
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        val engine = graph.engineExecutor.submit<InputEngine> {
            check(graph.rime.warmUp())
            checkNotNull(graph.rime.createNativeOrNull())
        }.get(60, TimeUnit.SECONDS)
        onMain {
            val editor = editor("前缀后缀").apply { setSelection(2) }
            val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
            val connection = checkNotNull(editor.onCreateInputConnection(info))
            val adapter = AndroidEditorConnection(2, 2) { connection }
            InputSessionController(adapter, { engine }, EmptyPersonalization).use { controller ->
                controller.start(info, InputLanguage.CHINESE, PrivacyConfiguration())
                fun choose(text: String) {
                    controller.handle(InputCommand.SelectSyllable)
                    val index = controller.state.snapshot.candidates.indexOfFirst { it.text == text }
                    assertTrue(index >= 0)
                    controller.handle(InputCommand.SelectCandidate(index))
                }
                fun checkPreedit(raw: String, visible: String, fixed: Boolean) {
                    val snapshot = controller.state.snapshot
                    assertEquals(raw, snapshot.rawInput)
                    assertEquals(fixed, snapshot.canUndoSelection)
                    assertEquals(visible, snapshot.composition.filterNot { it == ' ' || it == '\'' })
                    assertEquals("前缀" + snapshot.composition + "后缀", editor.text.toString())
                    assertEquals(2, BaseInputConnection.getComposingSpanStart(editor.text))
                    assertEquals(2 + snapshot.composition.length, BaseInputConnection.getComposingSpanEnd(editor.text))
                }
                "nihao".forEach { controller.handle(InputCommand.Text(it.toString())) }
                choose("你")
                "ma".forEach { controller.handle(InputCommand.Text(it.toString())) }
                choose("好")
                checkPreedit("nihaoma", "你好ma", true)
                controller.handle(InputCommand.Backspace)
                checkPreedit("nihaoma", "你haoma", true)
                controller.handle(InputCommand.Backspace)
                checkPreedit("nihaom", "你haom", true)
                controller.handle(InputCommand.Backspace)
                checkPreedit("nihao", "你hao", true)
                controller.handle(InputCommand.Backspace)
                checkPreedit("nihao", "nihao", false)
                controller.handle(InputCommand.Space)
                assertEquals("前缀你好后缀", editor.text.toString())
                assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
            }
        }
    }

    @Test fun changedTextCursorAndConnectionRejectReopening() = onMain {
        for (mutation in 0..2) {
            val editor = editor("")
            var connection = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
            val adapter = AndroidEditorConnection(0, 0) { connection }
            adapter.commitText("你好")
            adapter.updateSelection(2, 2)
            when (mutation) {
                0 -> { editor.setText("世界"); editor.setSelection(2) }
                1 -> { editor.setSelection(0); adapter.updateSelection(0, 0) }
                2 -> connection = checkNotNull(editor("").onCreateInputConnection(EditorInfo()))
            }
            val before = editor.text.toString()
            assertFalse(adapter.reopenCommittedText("你好"))
            assertEquals(before, editor.text.toString())
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
        }
    }

    private fun editor(value: String) = EditText(instrumentation.targetContext).apply {
        inputType = InputType.TYPE_CLASS_TEXT
        setText(value)
        setSelection(value.length)
    }

    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }

    private object EmptyPersonalization : PersonalizationStore {
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
        override fun recordUse(id: String, learningAllowed: Boolean) = Unit
    }
}
