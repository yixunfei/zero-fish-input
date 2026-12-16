package dev.zeroinput.ime.core

import dev.zeroinput.engine.api.*
import org.junit.Assert.*
import org.junit.Test

class CandidateWindowTest {
    @Test fun deferredReturnToAnEarlierChoiceKeepsItsHighlightAndStopsTheSuffix() {
        for ((command, suffix) in listOf(InputCommand.Space to "", InputCommand.SelectCandidate(0, "entry0") to "",
            InputCommand.Text(",") to ",", InputCommand.LiteralText("。") to "。",
            InputCommand.PairedText("（", "）") to "（）")) {
            val editor = PageEditor()
            val engine = Pages().apply { formatByPage = true }
            browsing(editor, 3, engine).use { input ->
                val visible = input.state.snapshot
                engine.deferPage = true
                input.handle(command)
                assertEquals(0, engine.selections)
                assertTrue(editor.attempts.isEmpty())
                assertTrue("Deferred selection must preserve the window", visible == input.state.snapshot)
                engine.deferPage = false
                input.handle(command)
                assertEquals(1, engine.selections)
                assertEquals(listOf("entry0", suffix).filter(String::isNotEmpty), editor.attempts)
            }
        }
    }

    @Test fun deferredReturnPartwayThroughAnEvictedWindowCanResumeInEitherDirection() {
        for (chooseLast in listOf(false, true)) {
            val editor = PageEditor()
            val engine = Pages().apply { formatByPage = true }
            browsing(editor, CandidateWindow.MAX_PAGES + 2, engine).use { input ->
                val before = input.state.snapshot
                engine.deferAt = 5
                input.handle(InputCommand.Space)
                assertTrue(editor.attempts.isEmpty())
                input.refreshPersonalization()
                assertTrue("A partial return must keep both ends selectable", before == input.state.snapshot)
                engine.deferAt = null
                val index = if (chooseLast) before.candidates.lastIndex else 0
                val choice = before.candidates[index]
                input.handle(InputCommand.SelectCandidate(index, choice.id))
                assertEquals(listOf(choice.text), editor.attempts)
                assertEquals(1, engine.selections)
            }
        }
    }

    @Test fun changedPageDuringADeferredReturnDiscardsTheStaleWindow() {
        val editor = PageEditor()
        val engine = Pages()
        browsing(editor, 2, engine).use { input ->
            engine.deferPage = true
            engine.changed = true
            input.handle(InputCommand.Space)
            assertTrue(editor.attempts.isEmpty())
            assertEquals(0, engine.selections)
            assertTrue("Only the refreshed page should be visible", engine.snapshot == input.state.snapshot)
        }
    }

    @Test fun retryAfterDeferredReturnMustReverifyTheOriginalReading() {
        val editor = PageEditor()
        val engine = Pages()
        browsing(editor, 2, engine).use { input ->
            engine.deferPage = true
            input.handle(InputCommand.Space)
            engine.deferPage = false
            engine.transform = { it.copy(input = "other") }
            input.handle(InputCommand.Space)
            assertTrue(editor.attempts.isEmpty())
            assertEquals(0, engine.selections)
            assertEquals("other", input.state.snapshot.candidates.first().input)
        }
    }

    @Test fun declinedPageWithDifferentSeparatorsKeepsPriorRowsAndAcceptsTheNextRequest() {
        val engine = Pages().apply { formatByPage = true }
        val window = CandidateWindow()
        var current = engine.snapshot
        repeat(3) { current = window.changePage(engine, current, PageDirection.NEXT).snapshot }
        val before = window.snapshot(current)
        engine.deferPage = true
        val waiting = window.changePage(engine, current, PageDirection.NEXT)
        assertFalse(waiting.consumed)
        assertEquals(before, window.snapshot(waiting.snapshot))
        engine.deferPage = false
        val next = window.changePage(engine, waiting.snapshot, PageDirection.NEXT)
        assertTrue(next.consumed)
        val visible = window.snapshot(next.snapshot)
        assertEquals(before.candidates, visible.candidates.take(before.candidates.size))
        assertEquals(20, visible.candidates.size)
        val first = checkNotNull(window.route(before.candidates.first().id))
        assertEquals("entry0", window.select(engine, first, next.snapshot).committedText)
    }

    @Test fun exhaustedPageKeepsHistoryButWithdrawsTheNextEdge() {
        val engine = Pages().apply { formatByPage = true }
        val window = CandidateWindow()
        val next = window.changePage(engine, engine.snapshot, PageDirection.NEXT)
        val before = window.snapshot(next.snapshot)
        engine.deferPage = true
        engine.exhausted = true
        val end = window.changePage(engine, next.snapshot, PageDirection.NEXT)
        assertEquals(before.copy(hasNextPage = false), window.snapshot(end.snapshot))
    }

    @Test fun declinedPageWithChangedInputStillDropsOldRows() {
        val engine = Pages()
        val window = CandidateWindow()
        val next = window.changePage(engine, engine.snapshot, PageDirection.NEXT)
        engine.deferPage = true
        engine.changedInput = true
        val changed = window.changePage(engine, next.snapshot, PageDirection.NEXT)
        assertEquals("hao", changed.snapshot.rawInput)
        assertFalse(window.isBrowsing)
        assertEquals(changed.snapshot, window.snapshot(changed.snapshot))
    }

    @Test fun unavailableFirstPageDoesNotChangeTheHighlightOrStartBrowsing() {
        for (advertised in listOf(false, true)) {
            val engine = Pages().apply { deferPage = true; initialHighlight = 2 }
            val window = CandidateWindow()
            val first = engine.snapshot.copy(hasNextPage = advertised)
            val update = window.changePage(engine, first, PageDirection.NEXT)
            assertFalse(update.consumed)
            assertEquals(first, window.snapshot(update.snapshot))
            assertFalse(window.isBrowsing)
        }
    }

    @Test fun matchingPersonalAndEngineWordsUseOnlyTheVisibleSelectionRoute() {
        for (restoreNative in listOf(false, true)) {
            val editor = PageEditor()
            val engine = Pages()
            val used = mutableListOf<String>()
            // The last six of 20 four-row engine pages start at entry56.
            val overlap = PersonalCandidatePaging.PAGE_SIZE
            val store = object : PagedPersonalizationStore, PersonalizationStore by NoOpPersonalizationStore {
                override fun suggestionPage(prefix: String, language: InputLanguage, offset: Int, limit: Int) =
                    PersonalSuggestionPage(List(limit) {
                        val index = offset + it
                        PersonalSuggestion("item$index", if (index == overlap) "entry56" else "word$index", 1, prefix)
                    }, hasMore = offset < PersonalCandidatePaging.MAX_PAGES * limit)
                override fun prepareUsageRecord(id: String): () -> Unit = { used += id }
            }
            InputSessionController(editor, { engine }, store).use { controller ->
                controller.start(android.view.inputmethod.EditorInfo().apply { inputType = android.text.InputType.TYPE_CLASS_TEXT },
                    InputLanguage.CHINESE, dev.zeroinput.ime.core.privacy.PrivacyConfiguration())
                fun choice() = controller.state.snapshot.candidates.single { it.text == "entry56" }
                repeat(19) { controller.handle(InputCommand.ChangeCandidatePage(PageDirection.NEXT)) }
                val native = choice()
                repeat(PersonalCandidatePaging.MAX_PAGES) { controller.handle(InputCommand.ChangeCandidatePage(PageDirection.NEXT)) }
                val personal = choice()
                assertEquals("personal:item$overlap", personal.id)
                if (restoreNative) {
                    controller.handle(InputCommand.ChangeCandidatePage(PageDirection.PREVIOUS))
                    assertEquals(native, choice())
                }
                val index = controller.state.snapshot.candidates.indexOf(choice())
                controller.handle(InputCommand.SelectCandidate(index, if (restoreNative) personal.id else native.id))
                assertTrue(editor.attempts.isEmpty())
                controller.handle(InputCommand.SelectCandidate(index, choice().id))
                assertEquals(listOf("entry56"), editor.attempts)
                assertEquals(if (restoreNative) 1 else 0, engine.selections)
                assertEquals(if (restoreNative) emptyList() else listOf("item$overlap"), used)
            }
        }
    }

    @Test fun punctuationAfterPagingCommitsTheDisplayedHighlightBeforeTheSuffix() {
        for ((command, suffix) in listOf(InputCommand.Text(",") to ",", InputCommand.LiteralText("。") to "。",
            InputCommand.PairedText("（", "）") to "（）")) {
            for (pages in listOf(1, CandidateWindow.MAX_PAGES + 1)) {
                val editor = PageEditor()
                browsing(editor, pages).use { controller ->
                    val visible = controller.state.snapshot
                    val highlighted = visible.candidates[visible.highlightedIndex].text
                    controller.handle(command)
                    assertEquals(listOf(highlighted, suffix), editor.attempts)
                    assertFalse(controller.state.snapshot.isComposing)
                    assertTrue(controller.state.snapshot.candidates.isEmpty())
                }
            }
        }
    }

    @Test fun rejectedEnterKeepsEarlierPageSelectable() {
        val editor = PageEditor()
        browsing(editor, 2).use { controller ->
            val first = controller.state.snapshot.candidates.first()
            editor.accept = false
            controller.handle(InputCommand.Enter)
            assertEquals(CommitTextResult.REJECTED, controller.state.directCommitFailure)
            editor.accept = true
            controller.handle(InputCommand.SelectCandidate(0, first.id))
            assertEquals(listOf("ni", first.text), editor.attempts)
        }
    }

    @Test fun changedInputOnTheLastStepBackCannotCommitAnOldChoice() {
        val editor = PageEditor()
        val engine = Pages()
        browsing(editor, CandidateWindow.MAX_PAGES + 1, engine).use { controller ->
            val visible = controller.state.snapshot.candidates
            val index = visible.size - 8
            engine.changedInput = true
            controller.handle(InputCommand.SelectCandidate(index, visible[index].id))
            assertEquals(0, engine.selections)
            assertTrue(editor.attempts.isEmpty())
            assertEquals("hao", controller.state.snapshot.rawInput)
            assertEquals(4, controller.state.snapshot.candidates.size)
        }
    }

    @Test fun changedReadingStopsSelectionAndSuffixUntilTheRefreshedRowIsChosen() {
        for (command in listOf(InputCommand.Space, InputCommand.LiteralText("。"), InputCommand.Text(","),
            InputCommand.PairedText("（", "）"), InputCommand.SelectCandidate(0, "entry0"))) {
            val editor = PageEditor()
            val engine = Pages()
            browsing(editor, 1, engine).use { controller ->
                engine.transform = { it.copy(input = "other") }
                controller.handle(command)
                assertEquals(0, engine.selections)
                assertTrue(editor.attempts.isEmpty())
                val refreshed = controller.state.snapshot.candidates.first()
                assertEquals("other", refreshed.input)
                controller.handle(InputCommand.SelectCandidate(0, refreshed.id))
                assertEquals(listOf(refreshed.text), editor.attempts)
            }
        }
    }

    @Test fun restoredSelectionChecksReadingKindAndMatchedInputButIgnoresRankAndDisplayNotes() {
        fun restore(transform: (Candidate) -> Candidate): EngineUpdate {
            val engine = Pages()
            val window = CandidateWindow()
            val current = window.changePage(engine, engine.snapshot, PageDirection.NEXT).snapshot
            val first = window.snapshot(current).candidates.first()
            engine.transform = transform
            return window.select(engine, checkNotNull(window.route(first.id)), current)
        }
        assertFalse(restore { it.copy(kind = CandidateKind.RELATED_READING) }.consumed)
        assertFalse(restore { it.copy(pinyinMatch = PinyinCandidateMatch("n", 0, 1, false)) }.consumed)
        assertEquals("entry0", restore { it.copy(score = 9, comment = "note") }.committedText)
    }

    private fun browsing(editor: PageEditor, pages: Int, engine: Pages = Pages()) =
        InputSessionController(editor, { engine }, NoOpPersonalizationStore).apply {
            start(android.view.inputmethod.EditorInfo().apply { inputType = android.text.InputType.TYPE_CLASS_TEXT },
                InputLanguage.CHINESE, dev.zeroinput.ime.core.privacy.PrivacyConfiguration())
            repeat(pages) { handle(InputCommand.ChangeCandidatePage(PageDirection.NEXT)) }
        }

    private class PageEditor : EditorConnection {
        var accept = true
        val attempts = mutableListOf<String>()
        override fun setComposingText(text: String) = Unit
        override fun finishComposingText() = Unit
        override fun commitText(text: String): Boolean { attempts += text; return accept }
        override fun deleteBeforeCursor() = Unit
        override fun performEditorAction(actionId: Int) = false
        override fun sendEnterKey() = Unit
    }

    @Test fun `same text with different readings retains both routes through personalization`() {
        val delegate = Pages()
        val engine = object : InputEngine by delegate {
            private fun reading(snapshot: EngineSnapshot) = snapshot.copy(candidates = snapshot.candidates.take(1).map {
                it.copy(text = "行", input = if (it.id == "entry0") "xing" else "hang")
            })
            override fun start(context: EditorContext) = reading(delegate.start(context))
            override fun changePage(direction: PageDirection) = delegate.changePage(direction).let {
                it.copy(snapshot = reading(it.snapshot))
            }
        }
        InputSessionController(PageEditor(), { engine }, NoOpPersonalizationStore).use { controller ->
            controller.start(android.view.inputmethod.EditorInfo().apply { inputType = android.text.InputType.TYPE_CLASS_TEXT },
                InputLanguage.CHINESE, dev.zeroinput.ime.core.privacy.PrivacyConfiguration())
            controller.handle(InputCommand.ChangeCandidatePage(PageDirection.NEXT))
            val candidates = controller.state.snapshot.candidates
            assertEquals(listOf("xing", "hang"), candidates.map { it.input })
            assertEquals(2, candidates.map { it.id }.distinct().size)
        }
    }

    @Test fun `page dependent preedit separators do not reset browsing or selection`() {
        val engine = Pages().apply { formatByPage = true }
        val window = CandidateWindow()
        var current = engine.snapshot
        val first = window.snapshot(current).candidates.first()
        repeat(4) {
            current = window.changePage(engine, current, PageDirection.NEXT).snapshot
            val visible = window.snapshot(current)
            assertEquals("ni", visible.composition)
            assertEquals(first, visible.candidates.first())
            assertEquals((it + 2) * 4, visible.candidates.size)
        }
        assertEquals("entry0", window.select(engine, checkNotNull(window.route(first.id)), current).committedText)
    }

    @Test fun `a real input change during paging still clears the old window`() {
        val engine = Pages()
        val window = CandidateWindow()
        val current = window.changePage(engine, engine.snapshot, PageDirection.NEXT).snapshot
        engine.changedInput = true
        val update = window.changePage(engine, current, PageDirection.NEXT)
        assertFalse(window.isBrowsing)
        assertEquals(update.snapshot, window.snapshot(update.snapshot))
    }

    @Test fun `first append preserves existing candidate identities and selection routes`() {
        val engine = Pages()
        val window = CandidateWindow()
        val first = window.snapshot(engine.snapshot).candidates
        val update = window.changePage(engine, engine.snapshot, PageDirection.NEXT)
        val result = window.snapshot(update.snapshot)
        assertEquals(first, result.candidates.take(first.size))
        val route = checkNotNull(window.route(first.first().id))
        assertEquals("entry0", window.select(engine, route, update.snapshot).committedText)
    }

    @Test fun `space selects the displayed highlight after browsing instead of the last native page`() {
        val editor = PageEditor()
        browsing(editor, 1).use { controller ->
            val visible = controller.state.snapshot
            val highlighted = visible.candidates[visible.highlightedIndex].text
            controller.handle(InputCommand.Space)
            assertEquals(listOf(highlighted), editor.attempts)
            assertEquals("entry0", highlighted)
        }
    }

    @Test fun `enter after browsing commits raw input and removes cached candidates`() {
        val editor = PageEditor()
        browsing(editor, 1).use { controller ->
            assertTrue(controller.state.snapshot.candidates.isNotEmpty())
            controller.handle(InputCommand.Enter)
            assertEquals(listOf("ni"), editor.attempts)
            assertFalse(controller.state.snapshot.isComposing)
            assertTrue(controller.state.snapshot.candidates.isEmpty())
        }
    }

    private object NoOpPersonalizationStore : PersonalizationStore {
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
        override fun recordUse(id: String, learningAllowed: Boolean) = Unit
    }

    @Test fun `all pages remain reachable while only six pages stay resident`() {
        val engine = Pages()
        val window = CandidateWindow()
        val seen = mutableSetOf<String>()
        var current = engine.snapshot
        seen += window.snapshot(current).candidates.map { it.text }
        repeat(19) {
            current = window.changePage(engine, current, PageDirection.NEXT).snapshot
            val visible = window.snapshot(current)
            assertTrue(visible.candidates.size <= CandidateWindow.MAX_PAGES * 4)
            seen += visible.candidates.map { it.text }
        }
        assertEquals(80, seen.size)
        assertFalse(window.snapshot(current).hasNextPage)
        repeat(14) { current = window.changePage(engine, current, PageDirection.PREVIOUS).snapshot }
        assertFalse(window.snapshot(current).hasPreviousPage)
        assertEquals("entry0", window.snapshot(current).candidates.first().text)
    }

    @Test fun `selecting an earlier visible page verifies and commits its original entry`() {
        val engine = Pages()
        val window = CandidateWindow()
        var current = engine.snapshot
        repeat(4) { current = window.changePage(engine, current, PageDirection.NEXT).snapshot }
        val candidate = window.snapshot(current).candidates[5]
        val update = window.select(engine, checkNotNull(window.route(candidate.id)), current)
        assertEquals("entry5", update.committedText)
    }

    @Test fun `a changed page cannot silently select another candidate`() {
        val engine = Pages()
        val window = CandidateWindow()
        val current = window.changePage(engine, engine.snapshot, PageDirection.NEXT).snapshot
        val candidate = window.snapshot(current).candidates.first()
        val route = checkNotNull(window.route(candidate.id))
        engine.changed = true
        assertFalse(window.select(engine, route, current).consumed)
        assertEquals(0, engine.selections)
    }

    private class Pages : InputEngine {
        private var page = 0
        var selections = 0
        var changed = false
        var formatByPage = false
        var deferPage = false
        var deferAt: Int? = null
        var exhausted = false
        var initialHighlight = 0
        var changedInput = false
        var transform: (Candidate) -> Candidate = { it }
        override val descriptor = EngineDescriptor("fixture", "fixture", "1", setOf(InputLanguage.CHINESE))
        override val snapshot get() = EngineSnapshot(if (changedInput) "hao" else "ni",
            if (formatByPage && page % 2 != 0) "n i" else "ni", List(4) {
            val id = page * 4 + it
            transform(Candidate("entry$id", if (changed) "changed$id" else "entry$id"))
        }, highlightedIndex = initialHighlight, hasNextPage = !exhausted && page < 19, hasPreviousPage = page > 0)
        override fun start(context: EditorContext) = reset()
        override fun handle(key: EngineKey) =
            EngineUpdate(if (selections > 0) EngineSnapshot.Empty else snapshot, consumed = false)
        override fun selectCandidate(index: Int): EngineUpdate {
            selections++
            return EngineUpdate(EngineSnapshot.Empty, snapshot.candidates[index].text)
        }
        override fun changePage(direction: PageDirection): EngineUpdate {
            if (deferPage || deferAt == page) return EngineUpdate(snapshot, consumed = false)
            page = (page + if (direction == PageDirection.NEXT) 1 else -1).coerceIn(0, 19)
            return EngineUpdate(snapshot)
        }
        override fun reset(): EngineSnapshot { page = 0; return snapshot }
        override fun close() = Unit
    }
}
