package dev.zeroinput.ime.textstego

import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.widget.TextView
import androidx.core.view.descendants
import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.core.stego.StegoCarrierCodec
import dev.zeroinput.ime.core.stego.StegoOperationGate
import dev.zeroinput.ime.core.stego.StegoTransport
import dev.zeroinput.ime.input.LocalDraftInput
import dev.zeroinput.ime.ui.*
import dev.zeroinput.security.message.MessageCredential
import dev.zeroinput.security.message.MessageCredentialMode
import dev.zeroinput.security.message.MessageEnvelope
import dev.zeroinput.security.message.MessageKdf
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StegoSubmissionFeedbackTest {
    @Test fun recoveringAnEngineRejectionDoesNotRequireASecondAcknowledgment() = withWorkspace { _, draft, _ ->
        val accepted = "A".repeat(512)
        for (finish in listOf(KeyboardAction.Enter, KeyboardAction.Space)) {
            assertTrue(draft.replaceCommittedText(accepted))
            draft.handle(KeyboardAction.Text("x"))
            draft.handle(finish)
            assertEquals(LocalDraftInput.SubmissionBlockReason.LENGTH_LIMIT, draft.submissionBlockReason)
            draft.handle(KeyboardAction.Backspace)
            assertTrue(draft.submittedText() == accepted)
        }
        draft.handle(KeyboardAction.Enter)
        assertNull(draft.submittedChars())
        draft.handle(KeyboardAction.Backspace)
        assertTrue(draft.submittedText() == accepted)
    }

    @Test fun laterShortEditsCannotAcknowledgeRejectedInputOrLoseAcceptedText() = withWorkspace { workspace, _, notices ->
        val accepted = "A".repeat(2047)
        assertTrue(workspace.pasteText(StegoField.SECRET, accepted))
        val draft = (field(workspace, "drafts") as Map<*, *>)[StegoField.SECRET] as LocalDraftInput
        workspace.type(KeyboardAction.LiteralText("汉"))
        workspace.type(KeyboardAction.LiteralText("!"))
        val view = field(workspace, "view") as ZeroInputView
        assertTrue(view.textStegoPanel.descendants.filterIsInstance<TextView>()
            .any { it.text.toString() == view.context.getString(R.string.stego_secret_length_limit) })
        notices.clear()
        workspaceAction(workspace, StegoAction.SAVE_FIELD)
        assertEquals(listOf(R.string.stego_secret_length_limit), notices)
        assertNull(draft.submittedChars())
        workspace.type(KeyboardAction.Backspace)
        assertTrue(draft.submittedText() == accepted + "!")
        workspace.type(KeyboardAction.Backspace)
        assertTrue(draft.submittedText() == accepted)

        workspace.type(KeyboardAction.LiteralText("汉"))
        workspace.type(KeyboardAction.Text("x"))
        assertNull(draft.submittedChars())
        workspace.type(KeyboardAction.Backspace)
        assertTrue(draft.submittedText() == accepted + "x")
        workspace.type(KeyboardAction.LiteralText("汉"))
        assertFalse(draft.replaceCommittedText("汉".repeat(683)))
        assertNull(draft.submittedChars())
        assertTrue(workspace.pasteText(StegoField.SECRET, "replacement"))
        assertTrue(draft.submittedText() == "replacement")
        workspace.type(KeyboardAction.LiteralText("汉".repeat(683)))
        draft.clear()
        assertTrue(draft.submittedText()?.isEmpty() == true)
    }

    @Test fun reentrantCommitCannotDismissANewPanelOrItsDraft() = withWorkspace { workspace, _, notices ->
        val view = field(workspace, "view") as ZeroInputView
        for (newStego in listOf(true, false)) {
            val gate = field(workspace, "gate") as StegoOperationGate
            assertTrue(gate.complete(requireNotNull(gate.begin()), false))
            val oldAction = view.textStegoPanel.onAction
            var commits = 0
            val target: (String) -> Boolean = {
                commits++
                workspace.close()
                view.closeAuxiliaryInput()
                if (newStego) {
                    view.openTextStego()
                    workspace.open(InputLanguage.ENGLISH, ChineseInputOptions())
                    workspace.type(KeyboardAction.LiteralText("replacement"))
                } else view.openPrivateDraft()
                false
            }
            workspace.javaClass.getDeclaredField("prepared").apply { isAccessible = true }.set(workspace, "fixture")
            workspace.javaClass.getDeclaredField("boundCommit").apply { isAccessible = true }.set(workspace, target)
            oldAction(StegoAction.CONFIRM)
            oldAction(StegoAction.CONFIRM)
            assertEquals(1, commits)
            assertTrue(notices.isEmpty())
            if (newStego) {
                assertTrue(workspace.current())
                val drafts = field(workspace, "drafts") as Map<*, *>
                assertTrue((drafts[StegoField.COVER] as LocalDraftInput).committedText() == "replacement")
            } else assertTrue(view.isPrivateDraftOpen)
        }
    }

    @Test fun fileOnlyCarrierClearsAndLeavesHiddenCredentialWhenParsedByNextOrPrepare() = withWorkspace { workspace, _, notices ->
        val envelope = MessageCredential(MessageCredentialMode.KEY_FILE, charArrayOf(), ByteArray(32)).use {
            MessageEnvelope().seal("cover".toCharArray(), "sample".toCharArray(), it, kdf = MessageKdf.NONE)
        }
        val full = StegoCarrierCodec.encode("cover", envelope, StegoTransport.VISIBLE_BASE64)
        val detached = StegoCarrierCodec.ciphertext(envelope)
        envelope.fill(0)
        for (carrier in listOf(full, detached)) for (action in listOf(StegoAction.NEXT, StegoAction.PREPARE)) {
            workspace.open(InputLanguage.ENGLISH, ChineseInputOptions())
            workspaceAction(workspace, StegoAction.DECRYPT)
            workspace.type(KeyboardAction.LiteralText(carrier))
            workspaceAction(workspace, StegoAction.CREDENTIAL)
            workspace.type(KeyboardAction.LiteralText("old fixture"))
            if (action == StegoAction.NEXT) workspaceAction(workspace, StegoAction.CARRIER)
            workspaceAction(workspace, action)
            if (action == StegoAction.PREPARE) assertEquals(R.string.stego_file_missing, notices.last())
            val target = if (carrier == full) StegoField.CARRIER else StegoField.COVER
            assertEquals(target, field(workspace, "field"))
            assertTrue((field(workspace, "credential") as CharSequence).isEmpty())
            workspace.type(KeyboardAction.LiteralText("!"))
            val draft = (field(workspace, "drafts") as Map<*, *>)[target] as LocalDraftInput
            assertTrue(draft.committedText().endsWith("!"))
            assertTrue((field(workspace, "credential") as CharSequence).isEmpty())
        }
    }

    @Test fun nonfinishingCompositionReportsUnfinishedInputForEncryptionAndDraftSave() = withWorkspace(InputLanguage.CHINESE) { workspace, draft, notices ->
        val controller = field(draft, "controller")
        val engine = controller.javaClass.getDeclaredField("engine").apply { isAccessible = true }
        (engine.get(controller) as InputEngine).close()
        engine.set(controller, StalledEngine())
        draft.handle(KeyboardAction.Text("x"))
        assertNull(draft.submittedChars())
        assertEquals(LocalDraftInput.SubmissionBlockReason.UNFINISHED_COMPOSITION, draft.submissionBlockReason)
        for (action in listOf(StegoAction.PREPARE, StegoAction.SAVE_FIELD)) {
            notices.clear()
            workspaceAction(workspace, action)
            assertEquals(listOf(R.string.stego_composition_unfinished), notices)
            assertTrue(workspace.current())
        }
    }

    @Test fun budgetRejectionKeepsItsOwnNoticeAndRequiresExplicitCancellation() = withWorkspace { workspace, draft, notices ->
        assertTrue(draft.replaceCommittedText("A".repeat(512)))
        draft.handle(KeyboardAction.LiteralText("x"))
        notices.clear()
        workspaceAction(workspace, StegoAction.SAVE_FIELD)
        assertEquals(listOf(R.string.stego_length_limit), notices)
        draft.handle(KeyboardAction.Backspace)
        val chars = requireNotNull(draft.submittedChars())
        try { assertEquals("A".repeat(512), String(chars)) } finally { chars.fill('\u0000') }
    }

    @Test fun retryFromCredentialRoutesBackspaceToTheOverBudgetSecret() = withWorkspace { workspace, cover, notices ->
        assertTrue(cover.replaceCommittedText("public cover"))
        workspaceAction(workspace, StegoAction.SECRET)
        val accepted = "A".repeat(2048)
        workspace.type(KeyboardAction.LiteralText(accepted))
        workspace.type(KeyboardAction.LiteralText("x"))
        workspaceAction(workspace, StegoAction.CREDENTIAL)
        workspace.type(KeyboardAction.LiteralText("fixture"))
        workspaceAction(workspace, StegoAction.REVEAL)
        workspaceAction(workspace, StegoAction.PREPARE)
        assertEquals(R.string.stego_secret_length_limit, notices.last())
        assertEquals(StegoField.SECRET, field(workspace, "field"))
        assertEquals(false, field(workspace, "reveal"))
        workspace.type(KeyboardAction.Backspace)
        val draft = (field(workspace, "drafts") as Map<*, *>)[StegoField.SECRET] as LocalDraftInput
        val recovered = requireNotNull(draft.submittedChars())
        try { assertEquals(accepted, String(recovered)) } finally { recovered.fill('\u0000') }
        assertEquals("fixture", field(workspace, "credential").toString())
    }

    private fun withWorkspace(
        language: InputLanguage = InputLanguage.ENGLISH,
        check: (StegoWorkspace, LocalDraftInput, MutableList<Int>) -> Unit,
    ) {
        val app = RuntimeEnvironment.getApplication() as ZeroInputApplication
        val view = ZeroInputView(ContextThemeWrapper(app, R.style.Theme_ZeroInput))
        val notices = mutableListOf<Int>()
        view.openTextStego()
        val workspace = StegoWorkspace({ app.graph }, Handler(Looper.getMainLooper()), view,
            { true }, { null }, { notices.add(it) }, {}, {}, false)
        try {
            workspace.open(language, ChineseInputOptions())
            @Suppress("UNCHECKED_CAST")
            val drafts = field(workspace, "drafts") as Map<StegoField, LocalDraftInput>
            check(workspace, drafts.getValue(StegoField.COVER), notices)
        } finally { workspace.close(); view.release() }
    }

    private fun workspaceAction(workspace: StegoWorkspace, action: StegoAction) {
        (field(workspace, "view") as ZeroInputView).textStegoPanel.onAction(action)
    }

    private fun field(owner: Any, name: String): Any = requireNotNull(owner.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(owner))

    /** A provider that cannot finish its preedit, without any budget rejection. */
    private class StalledEngine : InputEngine {
        override val descriptor = EngineDescriptor("fixture", "Fixture", "1", setOf(InputLanguage.CHINESE))
        override var snapshot = EngineSnapshot.Empty
        override fun start(context: EditorContext) = reset()
        override fun reset(): EngineSnapshot { snapshot = EngineSnapshot.Empty; return snapshot }
        override fun handle(key: EngineKey): EngineUpdate {
            snapshot = EngineSnapshot("x", "x", listOf(Candidate("fixture", "x")))
            return EngineUpdate(snapshot)
        }
        override fun selectCandidate(index: Int): EngineUpdate {
            val next = if (snapshot.rawInput == "x") "y" else "x"
            snapshot = EngineSnapshot(next, next, listOf(Candidate("fixture", next)))
            return EngineUpdate(snapshot)
        }
        override fun changePage(direction: PageDirection) = EngineUpdate(snapshot)
        override fun close() = Unit
    }
}
