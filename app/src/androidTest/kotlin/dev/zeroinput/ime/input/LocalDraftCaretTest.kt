package dev.zeroinput.ime.input

import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ui.DraftCaretUi
import dev.zeroinput.ime.ui.KeyboardAction
import org.junit.Assert.*
import org.junit.Test

class LocalDraftCaretTest {
    @Test fun movingAcrossAnEnglishWordPreservesTheSuffixAndExactCaretPosition() = onMain {
        withDraft(maxChars = 8) { draft, cursor ->
            draft.start(InputLanguage.ENGLISH)
            draft.appendImported("a.txt")
            draft.handle(KeyboardAction.MoveDraftCaret(1, cursor().revision))
            "Hel".forEach { draft.handle(KeyboardAction.Text(it.toString())) }
            draft.handle(KeyboardAction.MoveDraftCaret(5, cursor().revision))
            assertEquals("aHel.txt", draft.committedText())
            assertEquals(8, cursor().offset)
            assertNull(draft.submissionBlockReason)
        }
    }

    @Test fun tapCannotMoveTheCaretIntoTextReplacedWhileFinishingPinyin() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        var cursor = DraftCaretUi(0, 0)
        var replace = false
        lateinit var draft: LocalDraftInput
        draft = LocalDraftInput({ graph }, { false }, {}, { _, _, _ -> }, maxChars = 32,
            renderCaret = {
                cursor = it
                if (replace) {
                    replace = false
                    draft.replaceCommittedText("new")
                }
            })
        draft.use {
            draft.start(InputLanguage.CHINESE)
            draft.appendImported("tail")
            "nihao".forEach { draft.handle(KeyboardAction.Text(it.toString())) }
            replace = true
            draft.handle(KeyboardAction.MoveDraftCaret(1, cursor.revision))
            assertEquals(3, cursor.offset)
            draft.handle(KeyboardAction.LiteralText("!"))
            assertEquals("new!", draft.committedText())
            draft.handle(KeyboardAction.MoveDraftCaret(1, cursor.revision))
            draft.handle(KeyboardAction.LiteralText("-"))
            assertEquals("n-ew!", draft.committedText())
        }
    }

    @Test fun remaskingDuringPositioningCannotLeaveTheCaretInTheHiddenPrefix() = onMain {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        var cursor = DraftCaretUi(0, 0)
        var hide = false
        lateinit var draft: LocalDraftInput
        draft = LocalDraftInput({ graph }, { false }, {}, { _, _, _ ->
            if (hide) {
                hide = false
                draft.togglePrivateDraftVisibility()
            }
        }, maxChars = 64, maskCommitted = true, renderCaret = { cursor = it })
        draft.use {
            draft.start(InputLanguage.ENGLISH)
            val fixture = "abcd".repeat(10)
            draft.appendImported(fixture)
            draft.togglePrivateDraftVisibility()
            hide = true
            draft.handle(KeyboardAction.MoveDraftCaret(2, cursor.revision))
            assertFalse(draft.showFullPrivateDraft)
            assertEquals(32, cursor.offset)
            draft.handle(KeyboardAction.LiteralText("!"))
            assertTrue(draft.committedText() == fixture + "!")
        }
    }

    @Test fun literalDigitDoesNotLoseTheLastSlotToAnAutomaticWordSpace() = onMain {
        withDraft(maxChars = 4) { draft, cursor ->
            draft.start(InputLanguage.ENGLISH)
            "abc".forEach { draft.handle(KeyboardAction.Text(it.toString())) }
            draft.handle(KeyboardAction.LiteralText("1"))
            assertEquals("abc1", draft.committedText())
            assertEquals("abc1", draft.submittedText())
            assertEquals(4, cursor().offset)
        }
    }

    @Test fun pairedSymbolTouchesTheEnglishWordAndPreservesTheDraftSuffix() = onMain {
        withDraft { draft, cursor ->
            draft.start(InputLanguage.ENGLISH)
            draft.appendImported("tail")
            draft.handle(KeyboardAction.MoveDraftCaret(0, cursor().revision))
            "call".forEach { draft.handle(KeyboardAction.Text(it.toString())) }
            draft.handle(KeyboardAction.PairedText("(", ")"))
            assertEquals("call()tail", draft.committedText())
            assertEquals(5, cursor().offset)
        }
    }

    @Test fun deletionPreservesCompleteLongGraphemesAndRegionalIndicatorParity() = onMain {
        withDraft(maxChars = 256) { draft, cursor ->
            draft.start(InputLanguage.ENGLISH)
            val cluster = "🙂" + "\u0301".repeat(63)
            draft.appendImported(cluster + "tail")
            draft.handle(KeyboardAction.MoveDraftCaret(cluster.length, cursor().revision))
            draft.handle(KeyboardAction.Backspace)
            assertEquals("tail", draft.committedText())
            val indicator = String(Character.toChars(0x1F1E6))
            draft.replaceCommittedText(indicator.repeat(33))
            draft.handle(KeyboardAction.Backspace)
            assertEquals(indicator.repeat(32), draft.committedText())
        }
    }

    @Test fun deletingASeparatorMovesPastTheNewFlagOrLineBreakBeforeTheNextBackspace() = onMain {
        withDraft(maxChars = 256) { draft, cursor ->
            draft.start(InputLanguage.ENGLISH)
            for ((left, right) in listOf("🇨" to "🇳", "\r" to "\n", "🇨" to "🇳" + "\u0301".repeat(80))) {
                assertTrue(draft.replaceCommittedText("a${left}x${right}!"))
                draft.handle(KeyboardAction.MoveDraftCaret(2 + left.length, cursor().revision))
                draft.handle(KeyboardAction.Backspace)
                assertEquals("a$left$right!", draft.committedText())
                assertEquals(1 + left.length + right.length, cursor().offset)
                draft.handle(KeyboardAction.Backspace)
                assertEquals("a!", draft.committedText())
                assertEquals(1, cursor().offset)
            }
        }
    }

    @Test fun insertingBeforeCombiningMarksKeepsTheWholeCharacterBeforeTheCaret() = onMain {
        withDraft(maxChars = 128) { draft, cursor ->
            draft.start(InputLanguage.ENGLISH)
            val marks = "\u0301".repeat(80)
            for (mode in listOf("literal", "import", "composition")) {
                assertTrue(draft.replaceCommittedText(marks + "!"))
                draft.handle(KeyboardAction.MoveDraftCaret(0, cursor().revision))
                when (mode) {
                    "literal" -> draft.handle(KeyboardAction.LiteralText("e"))
                    "import" -> assertTrue(draft.appendImported("e"))
                    "composition" -> {
                        draft.handle(KeyboardAction.Text("e"))
                        draft.handle(KeyboardAction.MoveDraftCaret(0, cursor().revision))
                    }
                }
                assertEquals(mode, "e$marks!", draft.committedText())
                assertEquals(mode, 1 + marks.length, cursor().offset)
                draft.handle(KeyboardAction.Backspace)
                assertEquals(mode, "!", draft.committedText())
            }
        }
    }

    @Test fun pairsAndMiddleDeletionPreserveTheSuffixAndRejectStaleClicks() = onMain {
        withDraft { draft, cursor ->
            draft.start(InputLanguage.ENGLISH)
            draft.handle(KeyboardAction.PairedText("(", ")"))
            assertEquals(1, cursor().offset)
            draft.handle(KeyboardAction.LiteralText("a🙂"))
            assertEquals("(a🙂)", draft.committedText())
            draft.handle(KeyboardAction.Backspace)
            assertEquals("(a)", draft.committedText())
            val stale = cursor()
            draft.handle(KeyboardAction.MoveDraftCaret(0, stale.revision))
            draft.handle(KeyboardAction.LiteralText("X"))
            draft.handle(KeyboardAction.MoveDraftCaret(4, stale.revision))
            draft.handle(KeyboardAction.LiteralText("Y"))
            assertEquals("XY(a)", draft.committedText())
            draft.close()
            draft.start(InputLanguage.ENGLISH)
            draft.handle(KeyboardAction.MoveDraftCaret(1, stale.revision))
            assertEquals(0, cursor().offset)
        }
    }

    @Test fun rejectedTapsDoNotInvalidateTheCurrentTapOrFinishAnEnglishWord() = onMain {
        withDraft { draft, cursor ->
            draft.start(InputLanguage.ENGLISH)
            draft.appendImported("ab")
            val old = cursor()
            draft.handle(KeyboardAction.Text("x"))
            val current = cursor()
            val edit = draft.editRevision
            draft.handle(KeyboardAction.MoveDraftCaret(0, old.revision))
            draft.handle(KeyboardAction.MoveDraftCaret(3, current.revision))
            draft.handle(KeyboardAction.MoveDraftCaret(-1, current.revision))
            assertEquals(edit, draft.editRevision)
            assertEquals(current, cursor())
            assertEquals("ab", draft.committedText())
            draft.handle(KeyboardAction.MoveDraftCaret(1, current.revision))
            draft.handle(KeyboardAction.LiteralText("!"))
            assertEquals("a!bx", draft.committedText())
        }
    }

    @Test fun clickCompletesCompositionBeforeMovingWithoutLosingConvertedText() = onMain {
        withDraft { draft, cursor ->
            draft.start(InputLanguage.CHINESE)
            draft.appendImported("tail")
            draft.handle(KeyboardAction.MoveDraftCaret(0, cursor().revision))
            "nihao".forEach { draft.handle(KeyboardAction.Text(it.toString())) }
            draft.handle(KeyboardAction.MoveDraftCaret(4, cursor().revision))
            assertEquals("你好tail", draft.committedText())
            draft.handle(KeyboardAction.LiteralText("!"))
            assertEquals("你好tail!", draft.committedText())
        }
    }

    @Test fun hiddenPrefixCannotBePositionedUntilExplicitRevealAndOldProjectionIsRevoked() = onMain {
        withDraft(masked = true) { draft, cursor ->
            draft.start(InputLanguage.ENGLISH)
            draft.appendImported("abcdefg")
            val masked = cursor()
            draft.handle(KeyboardAction.MoveDraftCaret(0, masked.revision))
            assertEquals(7, masked.offset)
            assertEquals(masked, cursor())
            draft.togglePrivateDraftVisibility()
            draft.handle(KeyboardAction.MoveDraftCaret(2, cursor().revision))
            draft.handle(KeyboardAction.LiteralText("X"))
            assertEquals("abXcdefg", draft.committedText())
            draft.togglePrivateDraftVisibility()
            assertEquals(-1, cursor().offset)
            draft.handle(KeyboardAction.MoveDraftCaret(7, masked.revision))
            draft.handle(KeyboardAction.Backspace)
            assertEquals("abcdefg", draft.committedText())
        }
    }

    @Test fun middleInsertionHonorsCapacityAndCaretSnapsOutsideSurrogatePairs() = onMain {
        withDraft(maxChars = 4) { draft, cursor ->
            draft.start(InputLanguage.ENGLISH)
            draft.appendImported("a🙂b")
            draft.handle(KeyboardAction.MoveDraftCaret(2, cursor().revision))
            assertEquals(1, cursor().offset)
            draft.handle(KeyboardAction.LiteralText("X"))
            assertEquals("a🙂b", draft.committedText())
            assertEquals(1, cursor().offset)
            draft.handle(KeyboardAction.Backspace)
            assertEquals("🙂b", draft.committedText())
            draft.handle(KeyboardAction.LiteralText("X"))
            assertEquals("X🙂b", draft.committedText())
        }
    }

    private fun withDraft(masked: Boolean = false, maxChars: Int = 64,
                          action: (LocalDraftInput, () -> DraftCaretUi) -> Unit) {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        var cursor = DraftCaretUi(0, 0)
        val draft = LocalDraftInput({ graph }, { false }, {}, { _, _, _ -> }, maxChars,
            maskCommitted = masked, renderCaret = { cursor = it })
        try { action(draft) { cursor } } finally { draft.close() }
    }

    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }
}
