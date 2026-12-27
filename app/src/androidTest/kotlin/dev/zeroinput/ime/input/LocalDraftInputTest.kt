package dev.zeroinput.ime.input

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.userdata.UserTerm
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalDraftInputTest {
    @Test fun submittingEnglishKeepsExactSpellingWithinBothDraftBudgets() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        for (masked in listOf(false, true)) {
            var warnings = 0
            LocalDraftInput({ graph }, { false }, {}, { _, _, _ -> }, maxChars = 6, maxUtf8Bytes = 8,
                maskCommitted = masked, onLengthLimit = { warnings++ }).use { draft ->
                draft.start(InputLanguage.ENGLISH)
                assertTrue(draft.replaceCommittedText("汉"))
                "Won't".forEach { draft.handle(KeyboardAction.Text(it.toString())) }
                if (masked) {
                    val chars = requireNotNull(draft.submittedChars())
                    try { assertTrue(chars.contentEquals("汉Won't".toCharArray())) }
                    finally { chars.fill('\u0000') }
                } else assertEquals("汉Won't", draft.submittedText())
                assertEquals(0, warnings)
                assertNull(draft.submissionBlockReason)
            }
        }
    }

    @Test fun explicitEnglishSpaceAndCandidateStillRequireRoomForTheSeparator() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        for (command in listOf(InputCommand.Space, InputCommand.SelectCandidate(0))) {
            LocalDraftInput({ graph }, { false }, {}, { _, _, _ -> }, maxChars = 4).use { draft ->
                draft.start(InputLanguage.ENGLISH)
                draft.handle(KeyboardAction.Text("x"))
                draft.command(command)
                assertEquals("x ", draft.submittedText())
                assertTrue(draft.replaceCommittedText("abc"))
                draft.handle(KeyboardAction.Text("x"))
                draft.command(command)
                assertNull(draft.submittedText())
                assertEquals("abc", draft.committedText())
                draft.handle(KeyboardAction.Backspace)
                assertEquals("abc", draft.submittedText())
            }
        }
    }

    @Test fun rejectedSpellingCanBeShortenedOrRemovedWithoutDeletingAcceptedText() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        LocalDraftInput({ graph }, { false }, {}, { _, _, _ -> }, maxChars = 3).use { draft ->
            draft.start(InputLanguage.ENGLISH)
            draft.replaceCommittedText("abc")
            draft.handle(KeyboardAction.Text("n"))
            draft.handle(KeyboardAction.Text("o"))
            draft.handle(KeyboardAction.Enter)
            assertEquals(LocalDraftInput.SubmissionBlockReason.LENGTH_LIMIT, draft.submissionBlockReason)
            draft.handle(KeyboardAction.Backspace)
            assertNull(draft.submittedText())
            draft.command(InputCommand.Backspace)
            assertEquals("abc", draft.submittedText())

            draft.replaceCommittedText("ab")
            draft.handle(KeyboardAction.Text("n"))
            draft.handle(KeyboardAction.Text("o"))
            assertNull(draft.submittedText())
            draft.handle(KeyboardAction.Backspace)
            assertEquals("abn", draft.submittedText())
            draft.handle(KeyboardAction.Text("x"))
            assertNull(draft.submittedText())
            draft.handle(KeyboardAction.Backspace)
            assertEquals("abn", draft.submittedText())
        }
    }

    @Test fun rejectedDeliveryRetriesAtIdleWithoutLosingTheCurrentWord() {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        assertTrue(graph.engineExecutor.submit<Boolean> { graph.rime.warmUp() }.get(60, TimeUnit.SECONDS))
        val handler = Handler(Looper.getMainLooper())
        val reject = java.util.concurrent.atomic.AtomicBoolean(true)
        val rejected = CountDownLatch(1)
        var state = InputSessionState()
        var committed = ""
        val draft = LocalDraftInput({ graph }, { task ->
            if (reject.get()) {
                if (Looper.myLooper() != handler.looper) rejected.countDown()
                false
            } else handler.post(task)
        }, handler::removeCallbacks, { text, _, next -> committed = text; state = next }, maxChars = 64)
        try {
            onMain { draft.start(InputLanguage.CHINESE) }
            graph.engineExecutor.submit {}.get(20, TimeUnit.SECONDS)
            assertEquals(0L, rejected.count)
            reject.set(false)
            onMain {
                typePinyin(draft, "nihao")
                assertTrue(state.engineDescriptor?.isFallback == true)
                assertTrue(state.snapshot.rawInput == "nihao")
                assertTrue(committed.isEmpty())
                draft.handle(KeyboardAction.Space)
                assertTrue(committed == "你好")
            }
            graph.engineExecutor.submit {}.get(20, TimeUnit.SECONDS)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            onMain {
                assertEquals(graph.rime.descriptor.id, state.engineDescriptor?.id)
                assertTrue(committed == "你好")
                assertFalse(state.privacy.personalizationAllowed)
                assertFalse(state.privacy.learningAllowed)
            }
        } finally { onMain { draft.close() } }
    }

    @Test fun rejectedQuestionKeepsItsContentAndDismissalWorksAtTheFirstPosition() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        var caret = dev.zeroinput.ime.ui.DraftCaretUi(0, 0)
        var rendered = ""
        val draft = LocalDraftInput({ graph }, { false }, {}, { text, code, _ -> rendered = text + code },
            maxChars = 4, renderCaret = { caret = it })
        val editor = dev.zeroinput.ime.ai.AiConversationNameEditor(draft::submittedText, draft::replaceCommittedText,
            stopRequest = {}, renameConversation = { _, _ -> fail() }, render = {}, rejected = {})
        draft.use {
            draft.start(InputLanguage.ENGLISH)
            assertEquals("", draft.submittedText())
            assertTrue(draft.replaceCommittedText("a🙂b"))
            draft.handle(KeyboardAction.MoveDraftCaret(0, caret.revision))
            draft.handle(KeyboardAction.PairedText("(", ")"))
            editor.start(dev.zeroinput.ai.api.AiConversationSummary("saved", "old", 1))
            assertFalse(editor.active)
            assertNull(draft.submittedText())
            assertEquals("a🙂b", rendered)
            draft.command(dev.zeroinput.ime.core.InputCommand.Backspace)
            assertEquals(0, caret.offset)
            editor.start(dev.zeroinput.ai.api.AiConversationSummary("saved", "old", 1))
            assertEquals("old", rendered)
            editor.cancel()
            assertEquals("a🙂b", rendered)
        }
        assertEquals("", rendered)
        assertNull(draft.submittedText())
        assertNull(draft.submittedChars())
    }

    @Test fun interruptedHandoffCannotContinueTypingIntoTheReplacementDraft() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        var replace = false
        var visible = ""
        lateinit var draft: LocalDraftInput
        draft = LocalDraftInput({ graph }, { false }, {}, { text, code, _ -> visible = text + code },
            maxChars = 12, renderCaret = {
                if (replace) {
                    replace = false
                    draft.start(InputLanguage.ENGLISH)
                    draft.replaceCommittedText("new")
                }
            })
        draft.use {
            draft.start(InputLanguage.CHINESE)
            replace = true
            assertFalse(draft.appendPreedit("nihao"))
            assertEquals("new", visible)
            assertEquals("new", draft.committedText())
        }
    }

    @Test fun submissionCannotReturnTheReplacementSessionWhenRenderingRestartsTheDraft() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        var replace = false
        lateinit var draft: LocalDraftInput
        draft = LocalDraftInput({ graph }, { false }, {}, { _, _, _ ->
            if (replace) {
                replace = false
                draft.start(InputLanguage.ENGLISH)
                draft.replaceCommittedText("new")
            }
        }, maxChars = 8)
        draft.use {
            draft.start(InputLanguage.ENGLISH)
            draft.replaceCommittedText("old")
            replace = true
            assertNull(draft.submittedText())
            assertEquals("new", draft.submittedText())
            replace = true
            assertNull(draft.submittedChars())
        }
    }

    @Test fun typedUnicodeCannotExceedByteBudgetAndMaskedCallbacksNeverCopyCommittedText() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        var limits = 0
        val draft = LocalDraftInput({ graph }, { false }, {}, { text, _, _ -> assertEquals("", text) },
            maxChars = 2048, maxUtf8Bytes = 2048, emitCommittedText = false, onLengthLimit = { limits++ },
            preserveTextOnRejectedBackspace = true)
        try {
            draft.start(InputLanguage.ENGLISH)
            draft.handle(KeyboardAction.LiteralText("汉".repeat(682) + "ab"))
            assertEquals(684, draft.length)
            draft.handle(KeyboardAction.LiteralText("汉"))
            assertTrue(limits > 0)
            assertEquals(684, draft.length)
            assertNull(draft.submittedChars())
            draft.handle(KeyboardAction.Backspace)
            val recovered = requireNotNull(draft.submittedChars())
            try { assertEquals("汉".repeat(682) + "ab", String(recovered)) }
            finally { recovered.fill('\u0000') }
            draft.handle(KeyboardAction.Backspace)
            assertEquals(683, draft.length)
            draft.clear()
            draft.handle(KeyboardAction.LiteralText("😀".repeat(512)))
            val accepted = requireNotNull(draft.submittedChars())
            try { assertEquals(2048, String(accepted).toByteArray(Charsets.UTF_8).size) }
            finally { accepted.fill('\u0000') }
            assertFalse(draft.replaceCommittedText("汉".repeat(683)))
            assertFalse(draft.appendImported("x"))
        } finally { draft.close() }
    }
    @Test fun retryOfRejectedIdleEngineCommitRetainsLengthLimitUntilCancelled() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        val draft = LocalDraftInput({ graph }, { false }, {}, { _, _, _ -> }, maxChars = 1)
        try {
            draft.start(InputLanguage.ENGLISH)
            assertTrue(draft.replaceCommittedText("A"))
            draft.handle(KeyboardAction.Text("?"))
            assertEquals(LocalDraftInput.SubmissionBlockReason.LENGTH_LIMIT, draft.submissionBlockReason)
            draft.handle(KeyboardAction.Space)
            assertEquals(LocalDraftInput.SubmissionBlockReason.LENGTH_LIMIT, draft.submissionBlockReason)
            draft.command(dev.zeroinput.ime.core.InputCommand.Enter)
            assertNull(draft.submittedChars())
            draft.handle(KeyboardAction.Backspace)
            assertNull(draft.submissionBlockReason)
            assertEquals("A", draft.committedText())
        } finally { draft.close() }
    }

    @Test fun rejectedEnglishAndRealRimeCandidatesCannotSubmitAnIncompleteDraft() {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        val handler = Handler(Looper.getMainLooper())
        for (language in listOf(InputLanguage.ENGLISH, InputLanguage.CHINESE)) {
            val state = java.util.concurrent.atomic.AtomicReference(InputSessionState())
            val draft = LocalDraftInput({ graph }, handler::post, handler::removeCallbacks,
                { _, _, next -> state.set(next) }, maxChars = 3)
            try {
                onMain { draft.start(language) }
                if (language == InputLanguage.CHINESE) {
                    val deadline = SystemClock.uptimeMillis() + 60_000
                    while (state.get().engineDescriptor?.isFallback != false && SystemClock.uptimeMillis() < deadline) {
                        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                        SystemClock.sleep(50)
                    }
                    assertEquals("Real Rime must be adopted", false, state.get().engineDescriptor?.isFallback)
                }
                onMain {
                    draft.replaceCommittedText("ABC")
                    val code = if (language == InputLanguage.CHINESE) "ni" else "x"
                    code.forEach { draft.handle(KeyboardAction.Text(it.toString())) }
                    draft.command(dev.zeroinput.ime.core.InputCommand.SelectCandidate(0))
                    assertEquals(dev.zeroinput.ime.core.CommitTextResult.REJECTED, state.get().commitFailure)
                    repeat(2) { assertNull(draft.submittedChars()) }
                    assertTrue(state.get().snapshot.isComposing)
                    draft.handle(KeyboardAction.Backspace)
                    assertNull(state.get().commitFailure)
                    draft.handle(KeyboardAction.Backspace)
                    draft.handle(KeyboardAction.Backspace)
                    code.forEach { draft.handle(KeyboardAction.Text(it.toString())) }
                    draft.command(dev.zeroinput.ime.core.InputCommand.SelectCandidate(0))
                    val result = requireNotNull(draft.submittedChars())
                    try { assertEquals(if (language == InputLanguage.CHINESE) "A你" else "Ax ", String(result)) }
                    finally { result.fill('\u0000') }
                }
            } finally { onMain { draft.close() } }
        }
    }

    @Test fun backspaceRemovesWholeCommittedGraphemesInBothDraftModes() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        for (masked in listOf(false, true)) {
            var rendered = ""
            val draft = LocalDraftInput({ graph }, { false }, {}, { text, _, _ -> rendered = text },
                maxChars = 4096, maskCommitted = masked)
            try {
                draft.start(InputLanguage.ENGLISH)
                for (suffix in listOf("e\u0301", "👍🏽", "👩‍👩‍👧‍👦", "🇨🇳", "1\uFE0F\u20E3", "\r\n", "𠀀", "a")) {
                    assertTrue(draft.replaceCommittedText("前文" + suffix))
                    draft.handle(KeyboardAction.Backspace)
                    assertEquals("前文", draft.committedText())
                    assertEquals(if (masked) "••" else "前文", rendered)
                }
                assertTrue(draft.replaceCommittedText("x".repeat(2048) + "👍🏽"))
                draft.handle(KeyboardAction.Backspace)
                assertEquals("x".repeat(2048), draft.committedText())
                assertTrue(draft.replaceCommittedText("前文🇨🇳🇨"))
                draft.handle(KeyboardAction.Backspace)
                assertEquals("前文🇨🇳", draft.committedText())
                draft.handle(KeyboardAction.Backspace)
                assertEquals("前文", draft.committedText())
                draft.clear()
                draft.handle(KeyboardAction.Backspace)
                assertEquals("", draft.committedText())
            } finally { draft.close() }
            assertEquals("", draft.committedText())
        }
    }

    @Test fun layoutSpecificHandoffKeepsConvertiblePreeditWithoutPersonalization() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        for ((options, code) in listOf(
            dev.zeroinput.engine.api.ChineseInputOptions(keyboardLayout = dev.zeroinput.engine.api.ChineseKeyboardLayout.NINE_KEY) to "64",
            dev.zeroinput.engine.api.ChineseInputOptions(doublePinyinScheme = dev.zeroinput.engine.api.DoublePinyinScheme.MICROSOFT) to "n;",
        )) {
            var state = InputSessionState()
            var committed = ""
            val draft = LocalDraftInput({ graph }, { false }, {}, { text, _, next -> committed = text; state = next }, maxChars = 64)
            try {
                draft.start(InputLanguage.CHINESE, options)
                assertTrue(draft.appendPreedit(code))
                assertEquals("", committed)
                assertEquals(code, state.snapshot.rawInput)
                assertTrue(state.snapshot.isComposing)
                assertFalse(state.privacy.personalizationAllowed)
                assertFalse(state.privacy.learningAllowed)
            } finally { draft.close() }
        }
    }

    @Test fun preparedNativeEngineRestoresTheDraftWhilePinyinIsStillComposing() {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blocker = graph.engineExecutor.submit { entered.countDown(); check(release.await(30, TimeUnit.SECONDS)) }
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        val handler = Handler(Looper.getMainLooper())
        var state = InputSessionState()
        val draft = LocalDraftInput({ graph }, handler::post, handler::removeCallbacks, { _, _, next -> state = next }, maxChars = 64)
        try {
            onMain {
                draft.start(InputLanguage.CHINESE)
                typePinyin(draft, "zhongguoren")
                assertTrue(state.engineDescriptor?.isFallback == true)
            }
            release.countDown()
            // Deployment and session preparation can occupy both queue slots.
            // Observe the draft's adoption without submitting another worker task.
            awaitOnMain(timeoutMs = 60_000) { state.engineDescriptor?.id == graph.rime.descriptor.id }
            onMain {
                assertTrue(state.snapshot.isComposing)
                assertEquals(graph.rime.descriptor.id, state.engineDescriptor?.id)
                assertEquals("zhongguoren", state.snapshot.rawInput)
                assertEquals("中国人", state.snapshot.candidates.first().text)
                val composition = state.snapshot.composition
                repeat(3) {
                    draft.command(dev.zeroinput.ime.core.InputCommand.ChangeCandidatePage(dev.zeroinput.engine.api.PageDirection.NEXT))
                    assertEquals("Browsing must keep the active composition", composition, state.snapshot.composition)
                    assertTrue("Browsing must retain the first candidate", state.snapshot.candidates.any { it.text == "中国人" })
                }
                draft.handle(KeyboardAction.Space)
                assertEquals("中国人", draft.submittedText())
            }
            onMain {
                assertEquals(graph.rime.descriptor.id, state.engineDescriptor?.id)
                typePinyin(draft, "zhongguoren")
                assertEquals("中国人中国人", draft.submittedText())
                assertFalse(state.snapshot.isComposing)
                assertFalse(state.privacy.learningAllowed)
                assertFalse(state.privacy.personalizationAllowed)
            }
        } finally { release.countDown(); onMain { draft.close() }; blocker.get(10, TimeUnit.SECONDS) }
    }

    @Test fun sendingChineseDraftConvertsCompositionAndPreservesEverySegment() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        var state = InputSessionState()
        val draft = LocalDraftInput({ graph }, { false }, {}, { _, _, next -> state = next }, maxChars = 64)
        try {
            draft.start(InputLanguage.CHINESE)
            typePinyin(draft, "nihao")
            assertTrue(state.snapshot.isComposing)
            val expected = state.snapshot.candidates.first().text
            assertEquals(expected, draft.submittedText())
            typePinyin(draft, "zhongguo")
            assertEquals(expected + "中国", draft.submittedText())
            assertFalse(state.snapshot.isComposing)
            assertFalse(state.privacy.personalizationAllowed)
        } finally { draft.close() }
    }

    @Test fun partialSelectionRejectsLossyHandoffAndRetriesAfterClearingComposition() {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        assertTrue(graph.engineExecutor.submit<Boolean> { graph.rime.warmUp() }.get(60, TimeUnit.SECONDS))
        val handler = Handler(Looper.getMainLooper())
        var state = InputSessionState()
        val draft = LocalDraftInput({ graph }, handler::post, handler::removeCallbacks, { _, _, next -> state = next }, maxChars = 64)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blocker = graph.engineExecutor.submit { entered.countDown(); check(release.await(30, TimeUnit.SECONDS)) }
        try {
            assertTrue(entered.await(60, TimeUnit.SECONDS))
            assertTrue(graph.rime.runtime.isReady)
            onMain {
                draft.start(InputLanguage.CHINESE)
                typePinyin(draft, "zhongguoren")
                draft.command(dev.zeroinput.ime.core.InputCommand.SelectCandidate(0))
                assertTrue(state.snapshot.canUndoSelection)
            }
            release.countDown()
            graph.engineExecutor.submit {}.get(20, TimeUnit.SECONDS)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            onMain {
                assertTrue(state.engineDescriptor?.isFallback == true)
                assertTrue(state.snapshot.canUndoSelection)
                assertTrue(draft.clearComposition())
            }
            awaitOnMain { state.engineDescriptor?.id == graph.rime.descriptor.id }
            onMain {
                assertEquals("", draft.submittedText())
                typePinyin(draft, "zhongguoren")
                assertEquals("中国人", draft.submittedText())
                assertFalse(state.privacy.personalizationAllowed)
            }
        } finally { release.countDown(); onMain { draft.close() }; blocker.get(20, TimeUnit.SECONDS) }
    }

    @Test fun removingAnUndeliveredNativeResultCannotCloseTheReplacementDraft() {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        assertTrue(graph.engineExecutor.submit<Boolean> { graph.rime.warmUp() }.get(60, TimeUnit.SECONDS))
        val posted = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        var replacement: Long? = null
        lateinit var draft: LocalDraftInput
        draft = LocalDraftInput({ graph }, { posted.add(it) }, { callback ->
            posted.remove(callback)
            if (replacement == null) {
                draft.start(InputLanguage.ENGLISH)
                replacement = draft.sessionRevision
                draft.handle(KeyboardAction.Text("x"))
            }
        }, { _, _, _ -> }, maxChars = 32)
        try {
            onMain {
                draft.start(InputLanguage.CHINESE)
                draft.handle(KeyboardAction.LiteralText("old"))
            }
            graph.engineExecutor.submit {}.get(60, TimeUnit.SECONDS)
            val late = posted.toList()
            onMain {
                draft.close()
                assertNotNull(replacement)
                late.forEach(Runnable::run)
                assertEquals(replacement, draft.sessionRevision)
                draft.handle(KeyboardAction.Text("y"))
                assertEquals("xy", draft.submittedText())
            }
        } finally { onMain { draft.close() } }
    }

    @Test fun switchingToEnglishRetiresTheQueuedChineseEngineBeforeItsCallbackRuns() {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        assertTrue(graph.engineExecutor.submit<Boolean> { graph.rime.warmUp() }.get(60, TimeUnit.SECONDS))
        val posted = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        val removed = mutableListOf<Runnable>()
        var state = InputSessionState()
        val draft = LocalDraftInput({ graph }, { posted.add(it) }, { callback ->
            if (posted.remove(callback)) removed.add(callback)
        }, { _, _, next -> state = next }, maxChars = 32)
        try {
            onMain { draft.start(InputLanguage.CHINESE) }
            graph.engineExecutor.submit {}.get(60, TimeUnit.SECONDS)
            onMain {
                draft.handle(KeyboardAction.SwitchLanguage)
                assertEquals(1, removed.size)
                draft.handle(KeyboardAction.Text("x"))
                removed.single().run()
                draft.handle(KeyboardAction.Text("y"))
                assertEquals(InputLanguage.ENGLISH, state.language)
                assertEquals("xy", draft.submittedText())
            }
        } finally { onMain { draft.close() } }
    }

    @Test fun queuedNativeResultCannotReviveAClosedOrReplacedDraft() {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        val callbacks = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        var state = InputSessionState()
        var rendered = ""
        val draft = LocalDraftInput({ graph }, { callbacks.add(it); true }, { callbacks.remove(it) },
            { text, _, next -> rendered = text; state = next }, maxChars = 64)
        try {
            onMain { draft.start(InputLanguage.CHINESE); typePinyin(draft, "zhongguoren") }
            graph.engineExecutor.submit {}.get(60, TimeUnit.SECONDS)
            val stale = callbacks.toList()
            assertTrue(stale.isNotEmpty())
            onMain {
                draft.close()
                draft.start(InputLanguage.ENGLISH)
                draft.handle(KeyboardAction.LiteralText("public draft"))
                stale.forEach(Runnable::run)
                assertEquals(InputLanguage.ENGLISH, state.language)
                assertEquals("public draft", rendered)
                assertFalse(state.privacy.personalizationAllowed)
            }
        } finally { onMain { draft.close() } }
    }

    @Test fun boundedDraftDisablesPersonalizationAndClearsOnCloseOrRestart() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        val queued = mutableListOf<Runnable>()
        var value = ""
        var renders = 0
        var state = InputSessionState()
        val draft = LocalDraftInput({ graph }, { queued += it; true }, { queued.remove(it) }, { text, _, next ->
            value = text; state = next; renders++
        }, maxChars = 4, multiline = false)
        try {
            draft.start(InputLanguage.ENGLISH)
            assertFalse(state.privacy.learningAllowed)
            assertFalse(state.privacy.personalizationAllowed)
            draft.handle(KeyboardAction.LiteralText("😀ab"))
            assertEquals("😀ab", value)
            draft.handle(KeyboardAction.LiteralText("c"))
            assertEquals("😀ab", value)
            draft.handle(KeyboardAction.Backspace)
            draft.handle(KeyboardAction.Backspace)
            draft.handle(KeyboardAction.Backspace)
            assertEquals("", value)
            draft.handle(KeyboardAction.Enter)
            assertEquals("", value)
            draft.handle(KeyboardAction.LiteralText("test"))
            draft.clear()
            assertEquals("", value)
            draft.close()
            val closedRenders = renders
            draft.handle(KeyboardAction.LiteralText("late"))
            queued.toList().forEach(Runnable::run)
            assertEquals(closedRenders, renders)
            draft.start(InputLanguage.ENGLISH)
            assertEquals("", value)
        } finally { draft.close() }
    }

    @Test fun englishDraftNeitherPromotesNorLearnsPersonalCandidates() {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        val previous = graph.engineExecutor.submit<UserTerm?> {
            graph.userLexicon.list().singleOrNull {
                it.language == InputLanguage.ENGLISH && it.shortcut == "th" && it.value == "there"
            }
        }.get(60, TimeUnit.SECONDS)
        val fixture = graph.engineExecutor.submit<UserTerm> {
            if (previous == null) graph.userLexicon.addPhrase("th", "there", InputLanguage.ENGLISH, 100)
            else graph.userLexicon.updatePhrase(previous, "th", "there", InputLanguage.ENGLISH, 100)
        }.get(60, TimeUnit.SECONDS)
        var committed = ""
        var state = InputSessionState()
        val draft = LocalDraftInput({ graph }, { false }, {}, { text, _, next -> committed = text; state = next }, maxChars = 64)
        try {
            onMain {
                draft.start(InputLanguage.ENGLISH)
                typePinyin(draft, "th")
                assertFalse(state.privacy.learningAllowed)
                assertFalse(state.privacy.personalizationAllowed)
                assertEquals("th", state.snapshot.candidates.first().text)
                assertFalse(state.snapshot.candidates.any { it.id.startsWith("personal:") })
                val choice = state.snapshot.candidates.indexOfFirst { it.text == "there" }
                draft.command(dev.zeroinput.ime.core.InputCommand.SelectCandidate(choice))
                assertEquals("there ", committed)
            }
            graph.engineExecutor.submit {}.get(60, TimeUnit.SECONDS)
            assertEquals(100, graph.userLexicon.list().single { it.value == "there" && it.shortcut == "th" }.frequency)
        } finally {
            onMain { draft.close() }
            graph.engineExecutor.submit {
                if (previous == null) {
                    graph.userLexicon.remove(fixture)
                } else {
                    graph.userLexicon.updatePhrase(fixture, previous.shortcut, previous.value, previous.language, previous.frequency)
                }
                Unit
            }.get(60, TimeUnit.SECONDS)
        }
    }

    @Test fun draftRendersCommittedTextAndPreeditSeparately() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        var committed = ""
        var preedit = ""
        val draft = LocalDraftInput({ graph }, { false }, {}, { text, code, _ ->
            committed = text; preedit = code
        }, maxChars = 64)
        try {
            draft.start(InputLanguage.CHINESE)
            typePinyin(draft, "nih")
            // The unfinished code must stay out of the committed text; Rime
            // would even format it per syllable ("ni h").
            assertEquals("", committed)
            assertEquals("nih", preedit)
        } finally { draft.close() }
    }

    @Test fun handedOffReadingBecomesACompositionInsteadOfLetters() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        var committed = ""
        var preedit = ""
        val draft = LocalDraftInput({ graph }, { false }, {}, { text, code, _ ->
            committed = text; preedit = code
        }, maxChars = 64)
        try {
            draft.start(InputLanguage.CHINESE)
            assertTrue(draft.appendPreedit("hao"))
            assertEquals("", committed)
            assertEquals("hao", preedit)
            assertEquals("好", draft.submittedText())
        } finally { draft.close() }
    }

    private fun typePinyin(draft: LocalDraftInput, value: String) {
        value.forEach { draft.handle(KeyboardAction.Text(it.toString())) }
    }

    private fun awaitOnMain(timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            onMain { ready = condition() }
            if (ready) return
            SystemClock.sleep(50)
        }
        fail("Draft engine did not reach the expected state")
    }

    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }
}
