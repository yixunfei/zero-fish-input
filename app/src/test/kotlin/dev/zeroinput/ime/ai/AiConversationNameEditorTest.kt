package dev.zeroinput.ime.ai

import dev.zeroinput.ai.api.AiConversationSummary
import dev.zeroinput.ai.api.AiLimits
import org.junit.Assert.*
import org.junit.Test

class AiConversationNameEditorTest {
    private fun row(id: String, title: String) = AiConversationSummary(id, title, 1)

    @Test fun sessionResetDuringRequestStopCannotOpenATitleOverTheNewDraft() {
        val f = Fixture()
        f.onStop = {
            f.editor.reset()
            f.text = "next"
        }
        f.editor.start(row("saved", "old"))
        assertFalse(f.editor.active)
        assertFalse(f.renaming)
        assertEquals("next", f.text)
    }

    @Test fun resetDuringCancelCannotRestoreThePreviousQuestionOverTheNewDraft() {
        val f = Fixture()
        f.editor.start(row("saved", "old"))
        f.onExit = {
            f.onExit = {}
            f.editor.reset()
            f.text = "next"
        }
        f.editor.cancel()
        f.editor.save()
        assertEquals("next", f.text)
        assertFalse(f.editor.active)
        assertTrue(f.renames.isEmpty())
    }

    @Test fun emptyQuestionCanBeRestoredWhileUnavailableDraftNeverStartsRenaming() {
        val f = Fixture()
        f.text = ""
        f.available = false
        f.editor.start(row("saved", "old"))
        assertFalse(f.editor.active)
        assertFalse(f.renaming)
        assertEquals(0, f.stops)
        assertEquals("", f.text)
        f.available = true
        f.editor.start(row("saved", "old"))
        assertTrue(f.renaming)
        f.available = false
        f.editor.save()
        assertTrue(f.renaming)
        assertTrue(f.renames.isEmpty())
        f.available = true
        f.text = "updated"
        f.editor.save()
        assertEquals(listOf("saved" to "updated"), f.renames)
        assertEquals("", f.text)
    }

    @Test fun rejectedTitleImportRestoresQuestionAndDoesNotEnterRenameMode() {
        val f = Fixture(maxChars = 12)
        f.editor.start(row("saved", "x".repeat(13)))
        assertFalse(f.editor.active)
        assertFalse(f.renaming)
        assertEquals("question", f.text)
        assertEquals(1, f.stops)
        assertTrue(f.renames.isEmpty())
    }

    @Test fun invalidTitleExitsRenameModeAndRestoresQuestionBeforeReportingRejection() {
        for (invalid in listOf("   ", "x".repeat(AiLimits.MAX_TITLE_CHARS + 1), "bad\u0000title")) {
            val f = Fixture()
            f.editor.start(row("saved", "old"))
            f.text = invalid
            f.editor.save()
            assertFalse(f.editor.active)
            assertFalse(f.renaming)
            assertEquals("question", f.text)
            assertEquals(listOf("question"), f.rejectedDrafts)
            assertTrue(f.renames.isEmpty())
            f.editor.save()
            assertEquals(1, f.rejectedDrafts.size)
        }
    }

    @Test fun validTitleIsTrimmedAndQuestionIsRestoredAfterRename() {
        val f = Fixture()
        f.editor.start(row("saved", "old"))
        assertTrue(f.editor.active)
        f.text = "  new title  "
        f.editor.save()
        assertEquals(listOf("saved" to "new title"), f.renames)
        assertFalse(f.editor.active)
        assertEquals("question", f.text)
    }

    @Test fun restartingRenamePreservesOriginalQuestionAndCancelDoesNotRename() {
        val f = Fixture()
        f.editor.start(row("first", "first title"))
        f.text = "edited title"
        f.editor.start(row("second", "second title"))
        assertEquals("second title", f.text)
        f.editor.cancel()
        assertEquals("question", f.text)
        assertFalse(f.editor.active)
        assertTrue(f.renames.isEmpty())
    }

    private class Fixture(maxChars: Int = AiLimits.MAX_INPUT_CHARS) {
        var text = "question"
        var available = true
        var renaming = false
        var stops = 0
        var onStop: () -> Unit = {}
        var onExit: () -> Unit = {}
        val renames = mutableListOf<Pair<String, String>>()
        val rejectedDrafts = mutableListOf<String>()
        val editor = AiConversationNameEditor(
            draftText = { text.takeIf { available } },
            replaceDraft = { value ->
                if (value.length > maxChars) false else { text = value; true }
            },
            stopRequest = { stops++; onStop() }, renameConversation = { id, title -> renames += id.id to title },
            render = { renaming = it; if (!it) onExit() }, rejected = { rejectedDrafts += text },
        )
    }
}
