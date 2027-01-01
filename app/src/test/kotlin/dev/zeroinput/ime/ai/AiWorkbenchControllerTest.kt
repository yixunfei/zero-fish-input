package dev.zeroinput.ime.ai

import dev.zeroinput.ai.api.*
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.AiConfiguration
import dev.zeroinput.userdata.AiConversationRepository
import dev.zeroinput.userdata.AiProviderProfile
import dev.zeroinput.ime.core.privacy.SessionPrivacy
import dev.zeroinput.ime.core.privacy.PrivacyReason
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AiWorkbenchControllerTest {
    @Test fun staleListMutationCannotDeleteAnAppendOrOverwriteAnotherRename() {
        for (select in listOf(true, false)) for (remove in listOf(true, false)) {
            val f = Fixture()
            val second = Fixture(standalone = true, repository = f.repository)
            val original = AiConversation(title = "old")
            f.repository.upsert(original)
            if (select) {
                f.controller.selectConversation(original.id)
                f.flush()
            }
            f.controller.refreshConversations()
            f.flush()
            val seen = f.summaries.single()
            if (remove) f.controller.deleteConversation(seen) else f.controller.renameConversation(seen, "late")
            if (remove) {
                second.controller.selectConversation(original.id)
                second.flush()
                second.controller.submit(AiAction.ASK, "append", null)
                second.provider.emit(AiStreamEvent.Completed("answer"))
            } else second.controller.renameConversation(seen, "changed")
            second.flush()
            val committed = f.repository.list().single()
            assertNotEquals(original, committed)
            f.flush()
            assertEquals(listOf(committed), f.repository.list())
            assertEquals(1, f.listConflicts)
            assertEquals(f.repository.listSummaries(), f.summaries)
        }
    }

    @Test fun aSuccessfulRenameSurvivesSubmissionBeforeOrAfterItsUiCallback() {
        for (phase in 0..2) {
            val f = Fixture()
            val original = AiConversation(title = "old")
            f.repository.upsert(original)
            f.controller.selectConversation(original.id)
            f.flush()
            f.controller.renameConversation(f.target(), "renamed")
            if (phase >= 1) f.worker.drain()
            if (phase == 2) f.ui.drain()
            f.controller.submit(AiAction.ASK, "prompt", null)
            f.provider.emit(AiStreamEvent.Completed("answer"))
            f.flush()
            val stored = f.repository.list().single()
            assertEquals("renamed", stored.title)
            assertEquals(2, stored.messages.size)
            assertEquals(0, f.conflicts + f.listConflicts)
        }
    }

    @Test fun renameCannotInterruptStreamingOrSavingEvenForTheCurrentChat() {
        for (current in listOf(true, false)) {
            val f = Fixture()
            val old = AiConversation(title = "original")
            assertTrue(f.repository.upsert(old))
            val row = f.target()
            if (current) {
                f.controller.selectConversation(old.id)
                f.flush()
            }
            f.controller.submit(AiAction.ASK, "prompt", null)
            f.provider.emit(AiStreamEvent.Delta("partial"))
            f.ui.drain()
            f.controller.renameConversation(row, "during stream")
            f.flush()
            assertTrue(f.events.last() is AiStreamEvent.Delta)
            assertEquals(old, f.repository.find(old.id))
            f.provider.emit(AiStreamEvent.Completed("answer"))
            f.ui.drain()
            assertEquals(AiConversationSaveState.SAVING, f.saves.last())
            f.controller.renameConversation(row, "during save")
            f.flush()
            assertEquals(listOf(true), f.settled)
            assertEquals(listOf(AiConversationSaveState.SAVING, AiConversationSaveState.IDLE), f.saves)
            assertEquals(old.title, f.repository.find(old.id)?.title)
            assertEquals("answer", f.repository.list().single { it.messages.isNotEmpty() }.messages.last().content)
            assertTrue(f.events.last() is AiStreamEvent.Completed)
            assertEquals("answer", f.controller.consumeResult { true })
        }
    }

    @Test fun renameDuringPersistenceDoesNotLoseTheReplyEvenWhenStorageFails() {
        for (fail in listOf(true, false)) {
            val f = Fixture()
            val old = AiConversation(title = "original")
            assertTrue(f.repository.upsert(old))
            val row = f.target()
            f.store.failWrite = fail
            f.controller.submit(AiAction.ASK, "prompt", null)
            f.provider.emit(AiStreamEvent.Completed("answer"))
            f.ui.drain()
            f.controller.renameConversation(row, "during save")
            f.flush()
            assertEquals(listOf(!fail), f.settled)
            if (fail) {
                f.store.failWrite = false
                f.controller.renameConversation(row, "after failure")
                f.flush()
                assertEquals(AiConversationSaveState.UNSAVED, f.saves.last())
                assertEquals(1, f.storageFailures)
            } else {
                assertEquals(AiConversationSaveState.IDLE, f.saves.last())
                assertEquals(2, f.repository.list().single { it.id != old.id }.messages.size)
            }
            assertEquals(old, f.repository.find(old.id))
            assertFalse(AiStreamEvent.Cancelled in f.events)
            assertEquals("answer", f.controller.consumeResult { true })
        }
    }

    @Test fun waitingForOneSelectionCannotReplaceItWithAnotherSelectionOrDeletion() {
        val f = Fixture()
        val first = AiConversation(title = "first", messages = listOf(AiMessage(AiRole.USER, "previous")))
        val second = AiConversation(title = "second")
        assertTrue(f.repository.upsert(first))
        assertTrue(f.repository.upsert(second))
        val row = f.repository.listSummaries().single { it.id == second.id }
        f.controller.submit(AiAction.ASK, "prompt", null)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.ui.drain()
        val started = mutableListOf<String>()
        assertTrue(f.controller.selectConversation(first.id) { started += first.id })
        assertEquals(AiConversationSaveState.WAITING, f.saves.last())
        assertFalse(f.controller.selectConversation(second.id) { started += second.id })
        f.controller.deleteConversation(row) { fail() }
        f.controller.renameConversation(row, "renamed")
        f.flush()
        assertEquals(listOf(first.id), started)
        assertEquals(first.messages, f.controller.contextState.messages)
        assertEquals(second, f.repository.find(second.id))
        assertEquals(listOf(true), f.settled)
    }

    @Test fun selectingHistoryWaitsForPersistenceAtBothEntryPoints() {
        for (standalone in listOf(true, false)) {
            val f = Fixture(standalone = standalone)
            val old = AiConversation(title = "fixture")
            assertTrue(f.repository.upsert(old))
            f.controller.refreshConversations()
            f.flush()
            f.controller.submit(AiAction.ASK, "prompt", null)
            f.provider.emit(AiStreamEvent.Completed("reply"))
            f.ui.drain()
            assertTrue(f.saves.last() == AiConversationSaveState.SAVING)
            assertTrue(f.controller.contextState.messages.size == 2)
            var resets = 0
            f.controller.selectConversation(f.summaries.single().id) { resets++ }
            assertEquals(0, resets)
            f.flush()
            assertEquals(1, resets)
            assertEquals(2, f.repository.list().single { it.id != old.id }.messages.size)
            assertTrue(f.repository.list().size == 2 && f.controller.contextState.messages.isEmpty())
            assertTrue(f.settled == listOf(true) && f.storageFailures == 0 && f.saves.last() == AiConversationSaveState.IDLE)
        }
    }

    @Test fun deletingAnotherChatCannotStopAStreamOrDropQueuedPrompts() {
        for (continuing in listOf(true, false)) {
            val f = Fixture(standalone = true)
            val other = AiConversation(title = "other")
            assertTrue(f.repository.upsert(other))
            val row = f.target()
            if (continuing) {
                val active = AiConversation(title = "current")
                assertTrue(f.repository.upsert(active))
                f.controller.selectConversation(active.id)
                f.flush()
            }
            val pending = mutableListOf<String>()
            val queue = AiChatQueue({ true }, { f.ui.execute(it); true },
                { f.controller.submit(it.action, it.text, it.target) }, f.controller::stop) { messages, _ ->
                pending.clear()
                pending.addAll(messages.map { it.text })
            }
            for (prompt in listOf("active", "second", "third")) {
                assertTrue(queue.send(AiChatQueue.Message(AiAction.ASK, prompt, null)))
            }
            f.provider.emit(AiStreamEvent.Delta("partial"))
            f.ui.drain()
            f.controller.deleteConversation(row, queue::reset)
            f.flush()
            assertTrue(queue.busy)
            assertNull(f.repository.find(other.id))
            assertEquals(listOf("second", "third"), pending)
            assertEquals(0, f.provider.cancellations)
            assertTrue(f.events.last() is AiStreamEvent.Delta)
            f.provider.emit(AiStreamEvent.Completed("answer"))
            f.flush()
            assertEquals(listOf(true), f.settled)
            assertEquals("answer", f.repository.list().single { it.id != other.id }.messages.last().content)
            queue.completed()
            f.ui.drain()
            assertEquals(listOf("active", "second"), f.provider.requests.map { it.input })
            assertEquals(listOf("third"), pending)
        }
    }

    @Test fun deletingTheCurrentChatStillRevokesTheActiveStreamAndIgnoresLateCompletion() {
        val f = Fixture()
        val active = AiConversation(title = "current")
        assertTrue(f.repository.upsert(active))
        f.controller.selectConversation(active.id)
        f.flush()
        f.controller.submit(AiAction.ASK, "active", null)
        var resets = 0
        f.controller.deleteConversation(f.target()) { resets++ }
        f.provider.emit(AiStreamEvent.Completed("too late"))
        f.flush()
        assertEquals(1, resets)
        assertEquals(1, f.provider.cancellations)
        assertEquals(AiStreamEvent.Cancelled, f.events.last())
        assertTrue(f.repository.list().isEmpty())
        assertTrue(f.settled.isEmpty())
        assertNull(f.controller.consumeResult { true })
    }

    @Test fun unrelatedDeletionSurvivesTheNextPromptButNotRevocationAndKeepsOtherRenames() {
        for (revoke in listOf(true, false)) {
            val f = Fixture()
            val first = AiConversation(title = "first")
            val second = AiConversation(title = "second")
            assertTrue(f.repository.upsert(first))
            assertTrue(f.repository.upsert(second))
            val rows = f.repository.listSummaries().associateBy { it.id }
            f.controller.renameConversation(rows.getValue(first.id), "renamed")
            f.controller.deleteConversation(rows.getValue(second.id)) { fail() }
            if (revoke) f.controller.invalidate() else f.controller.submit(AiAction.ASK, "next", null)
            f.flush()
            if (revoke) {
                assertEquals(first, f.repository.find(first.id))
                assertEquals(second, f.repository.find(second.id))
            } else {
                assertEquals("renamed", f.repository.find(first.id)?.title)
                assertNull(f.repository.find(second.id))
                assertTrue(f.events.last() is AiStreamEvent.Started)
            }
        }
    }

    @Test fun deletingAnUnrelatedChatWaitsForTheSaveAndChecksItsOriginalRevision() {
        val f = Fixture()
        assertTrue(f.repository.upsert(AiConversation(title = "previous")))
        val row = f.target()
        f.controller.submit(AiAction.ASK, "prompt", null)
        f.provider.emit(AiStreamEvent.Completed("reply"))
        f.ui.drain()
        var resets = 0
        f.controller.deleteConversation(row) { resets++ }
        assertEquals(0, resets)
        f.flush()
        assertEquals(0, resets)
        assertEquals(listOf(AiConversationSaveState.SAVING, AiConversationSaveState.WAITING,
            AiConversationSaveState.IDLE), f.saves)
        assertEquals("reply", f.controller.consumeResult { true })
        assertEquals(2, f.repository.list().single().messages.size)
        assertEquals(2, f.controller.contextState.messages.size)
    }

    @Test fun aChangedRowCannotBeDeletedAfterWaitingForAnUnrelatedSave() {
        val f = Fixture()
        val old = AiConversation(title = "original")
        assertTrue(f.repository.upsert(old))
        val row = f.target()
        f.controller.submit(AiAction.ASK, "prompt", null)
        f.provider.emit(AiStreamEvent.Completed("reply"))
        f.ui.drain()
        f.controller.deleteConversation(row) { fail() }
        val updated = checkNotNull(f.repository.rename(row, "changed"))
        f.flush()
        assertEquals(updated, f.repository.find(old.id))
        assertEquals(1, f.listConflicts)
        assertEquals("reply", f.controller.consumeResult { true })
    }

    @Test fun historyCannotDiscardAnUnsavedAnswerOrDefeatRevocation() {
        for (delete in listOf(true, false)) for (revoke in listOf(true, false)) {
            val f = Fixture()
            assertTrue(f.repository.upsert(AiConversation(title = "previous")))
            val row = f.target()
            f.store.failWrite = true
            f.controller.submit(AiAction.ASK, "prompt", null)
            f.provider.emit(AiStreamEvent.Completed("reply"))
            f.ui.drain()
            fun act() {
                if (delete) f.controller.deleteConversation(row) else f.controller.selectConversation(row.id)
            }
            act()
            if (revoke) f.controller.invalidate()
            f.flush()
            assertEquals(1, f.repository.list().size)
            if (revoke) {
                assertTrue(f.settled.isEmpty())
                assertTrue(f.controller.contextState.messages.isEmpty())
            } else {
                act()
                f.flush()
                assertEquals(AiConversationSaveState.UNSAVED, f.saves.last())
                assertEquals(2, f.controller.contextState.messages.size)
                assertEquals(1, f.storageFailures)
            }
        }
    }

    @Test fun newChatWaitsForACompletedTurnAndRequiresExplicitDiscardIfItsSaveFails() {
        for (failure in listOf(false, true)) {
            val f = Fixture()
            f.store.failWrite = failure
            f.controller.submit(AiAction.ASK, "question", null)
            f.provider.emit(AiStreamEvent.Completed("answer"))
            f.ui.drain()
            var started = 0
            assertEquals(AiConversationSaveState.SAVING, f.saves.last())
            f.controller.newConversation { started++ }
            assertEquals(AiConversationSaveState.WAITING, f.saves.last())
            assertEquals(0, started)
            assertEquals(2, f.controller.contextState.messages.size)
            f.flush()
            assertEquals(listOf(!failure), f.settled)
            if (failure) {
                assertEquals(AiConversationSaveState.UNSAVED, f.saves.last())
                assertEquals(0, started)
                assertEquals(2, f.controller.contextState.messages.size)
                assertEquals(1, f.storageFailures)
                assertEquals("answer", f.controller.consumeResult { true })
                f.controller.newConversation { started++ }
            } else assertEquals(2, f.repository.list().single().messages.size)
            assertEquals(1, started)
            assertTrue(f.controller.contextState.messages.isEmpty())
            assertEquals(AiConversationSaveState.IDLE, f.saves.last())
        }
    }

    @Test fun revocationDuringDeferredNewChatCancelsTheSaveAndTheUiTransition() {
        val f = Fixture()
        f.controller.submit(AiAction.ASK, "fixture", null)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.ui.drain()
        f.controller.newConversation { fail("revoked") }
        f.controller.invalidate()
        f.flush()
        assertTrue(f.repository.list().isEmpty())
        assertEquals(AiConversationSaveState.IDLE, f.saves.last())
    }

    @Test fun newChatDoesNotLeaveTheHistoryLoadingBeforeOrAfterTheRead() {
        for (read in listOf(false, true)) {
            val f = Fixture()
            f.repository.upsert(AiConversation(title = "fixture"))
            f.controller.refreshConversations()
            if (read) f.worker.drain()
            f.controller.newConversation()
            f.flush()
            assertEquals("fixture", f.summaries.single().title)
            assertFalse(f.historyLoading.last())
        }
    }

    @Test fun revokedContextDropsPendingRowsAndEndsTheHistoryLoadingState() {
        for (read in listOf(false, true)) {
            val f = Fixture()
            f.repository.upsert(AiConversation(title = "fixture"))
            f.controller.refreshConversations()
            if (read) f.worker.drain()
            f.contextCurrent = false
            f.flush()
            assertTrue(f.summaries.isEmpty())
            assertFalse(f.historyLoading.last())
            assertTrue(f.historyFailed.last())
        }
    }

    @Test fun reopeningWorkbenchResetsRemoteReasoningToTheDefault() {
        val f = Fixture(save = false)
        f.controller.setReasoningMode(AiReasoningMode.DEEP)
        f.controller.submit(AiAction.ASK, "first", null)
        assertEquals(AiReasoningMode.DEEP, f.provider.requests.single().reasoningMode)
        f.controller.invalidate()
        f.controller.restoreModelMode()
        f.controller.submit(AiAction.ASK, "second", null)
        assertEquals(AiReasoningMode.DEFAULT, f.provider.requests.last().reasoningMode)
    }

    @Test fun deletionFromAnotherEntryRevokesLoadedAndPendingTurnsBeforeLateDelivery() {
        for (phase in 0..2) {
            val keyboard = Fixture()
            val assistant = Fixture(standalone = true, repository = keyboard.repository)
            val saved = AiConversation(title = "fixture", messages = listOf(AiMessage(AiRole.USER, "fixture")))
            keyboard.repository.upsert(saved)
            assistant.controller.selectConversation(saved.id)
            assistant.worker.drain()
            if (phase > 0) {
                assistant.ui.drain()
                assistant.controller.submit(AiAction.ASK, "new question", null)
                assistant.provider.emit(AiStreamEvent.Completed("answer"))
                if (phase == 2) assistant.ui.drain()
            }
            keyboard.controller.deleteConversation(keyboard.target())
            keyboard.flush()
            assistant.flush()
            assertTrue(keyboard.repository.list().isEmpty())
            assertTrue(assistant.controller.contextState.messages.isEmpty())
            assertNull(assistant.controller.consumeResult { true })
            assistant.controller.submit(AiAction.ASK, "fresh", null)
            assertNull(assistant.provider.requests.last().conversationId)
            assertTrue(assistant.provider.requests.last().history.isEmpty())
        }
    }

    @Test fun concurrentRenameOrAppendCannotBeOverwrittenByALateSaveFromAnotherEntry() {
        for (rename in listOf(true, false)) {
            val keyboard = Fixture()
            val assistant = Fixture(standalone = true, repository = keyboard.repository)
            val saved = AiConversation(title = "title", messages = listOf(AiMessage(AiRole.USER, "initial")))
            keyboard.repository.upsert(saved)
            listOf(keyboard, assistant).forEach { it.controller.selectConversation(saved.id); it.flush() }
            assistant.controller.submit(AiAction.ASK, "stale question", null)
            assistant.provider.emit(AiStreamEvent.Completed("stale answer"))
            assistant.ui.drain()
            if (rename) keyboard.controller.renameConversation(keyboard.target(), "renamed")
            else {
                keyboard.controller.submit(AiAction.ASK, "first question", null)
                keyboard.provider.emit(AiStreamEvent.Completed("first answer"))
            }
            keyboard.flush()
            val first = keyboard.repository.list().single()
            assertTrue(first != saved)
            assistant.flush()
            assertEquals(first, keyboard.repository.list().single())
            assertEquals(1, assistant.conflicts)
            assertEquals(listOf(false), assistant.settled)
            assertTrue(assistant.controller.contextState.messages.isEmpty())
            assertEquals("stale answer", assistant.controller.consumeResult { true })
            assistant.controller.submit(AiAction.ASK, "fresh", null)
            assertNull(assistant.provider.requests.last().conversationId)
            assertTrue(assistant.provider.requests.last().history.isEmpty())
        }
    }

    @Test fun lateDeletionOrRenameOfAnotherRecordDoesNotDetachTheNewSelection() {
        val f = Fixture()
        val old = AiConversation(title = "old")
        val next = AiConversation(title = "next", messages = listOf(AiMessage(AiRole.USER, "new")))
        f.repository.upsert(old)
        f.repository.upsert(next)
        f.controller.selectConversation(old.id)
        f.flush()
        f.repository.delete(f.repository.listSummaries().first { it.id == old.id })
        f.controller.selectConversation(next.id)
        f.flush()
        f.controller.renameConversation(AiConversationSummary(old.id, old.title, old.updatedAtEpochMillis), "late")
        f.flush()
        assertEquals(0, f.conflicts)
        assertEquals(next.messages, f.controller.contextState.messages)
        f.controller.submit(AiAction.ASK, "continue", null)
        assertEquals(next.id, f.provider.requests.single().conversationId)
    }

    @Test fun deletingAPendingLoadCannotCancelANewQuestionAfterTheLoadWasRevoked() {
        val f = Fixture()
        val old = AiConversation(title = "old")
        f.repository.upsert(old)
        f.controller.selectConversation(old.id)
        f.worker.drain()
        f.controller.newConversation()
        f.controller.submit(AiAction.ASK, "fresh", null)
        f.repository.delete(f.repository.listSummaries().first { it.id == old.id })
        f.provider.emit(AiStreamEvent.Completed("new answer"))
        f.flush()
        assertEquals("new answer", f.controller.consumeResult { true })
        assertNotEquals(old.id, f.repository.list().single().id)
    }

    @Test fun editingBeforeTheFirstSaveRunsCanPersistBothTurnsWithoutRevivingADeletedId() {
        val f = Fixture()
        for (index in 1..2) {
            f.controller.submit(AiAction.ASK, "question $index", null)
            f.provider.emit(AiStreamEvent.Completed("answer $index"))
            f.ui.drain()
        }
        f.flush()
        assertEquals(4, f.repository.list().single().messages.size)
        assertEquals(0, f.conflicts)
    }

    @Test fun budgetWarningMatchesTheHistorySentBeforeAndAfterChoosingRecent() {
        val f = Fixture(save = false, standalone = true)
        repeat(8) { index ->
            f.controller.submit(AiAction.ASK, "q$index", null)
            f.provider.emit(AiStreamEvent.Completed("a$index"))
            f.flush()
        }
        assertTrue(f.controller.contextState.latestTurnOmitted)
        assertEquals("a5", f.provider.requests.last().history.last().content)
        assertTrue(f.controller.recentHistory(f.controller.contextState.revision))
        f.controller.submit(AiAction.ASK, "follow up", null)
        assertFalse(f.controller.contextState.latestTurnOmitted)
        assertEquals("a7", f.provider.requests.last().history.last().content)
    }

    @Test fun laterCompactionRollsThePriorSummaryForwardAndContextEditsRevokeUndo() {
        val f = Fixture(save = false, standalone = true)
        repeat(3) { index ->
            f.controller.submit(AiAction.ASK, "question $index", null)
            f.provider.emit(AiStreamEvent.Completed("answer $index")); f.flush()
        }
        val replies = mutableListOf<Result<AiCompactionProposal>>()
        assertTrue(f.controller.requestCompaction(f.controller.contextState.revision, replies::add))
        f.provider.emit(AiStreamEvent.Completed("First public summary")); f.flush()
        assertTrue(f.controller.applyCompaction(replies.removeFirst().getOrThrow()))
        f.controller.submit(AiAction.ASK, "new public question", null)
        f.provider.emit(AiStreamEvent.Completed("new public answer")); f.flush()
        assertFalse(f.controller.undoCompaction())
        assertTrue(f.controller.requestCompaction(f.controller.contextState.revision, replies::add))
        assertEquals("First public summary", f.provider.requests.last().references.single().text)
        assertEquals(listOf("question 2", "answer 2"), f.provider.requests.last().history.map { it.content })
        f.provider.emit(AiStreamEvent.Completed("Combined public summary")); f.flush()
        assertTrue(f.controller.applyCompaction(replies.single().getOrThrow()))
        assertEquals("Combined public summary", f.controller.contextState.references.single().text)
        assertEquals(8, f.controller.contextState.messages.size)
        f.controller.clearContext(f.controller.contextState.revision)
        assertFalse(f.controller.undoCompaction())
    }

    @Test fun compactionRequiresPreviewApplyAndUndoPreservesOriginalMessagesAndOtherSources() {
        val f = Fixture(save = false, standalone = true)
        repeat(3) { index ->
            f.controller.submit(AiAction.ASK, "question $index", null)
            f.provider.emit(AiStreamEvent.Completed("answer $index")); f.flush()
        }
        val role = AiPersona("id", "Public role", "", "Be concise")
        f.controller.selectWorkspace(f.controller.contextState.revision, AiWorkspaceContext(role))
        f.controller.addReferences(f.controller.contextState.revision, listOf(AiReference("Excluded public page")))
        val before = f.controller.contextState
        val replies = mutableListOf<Result<AiCompactionProposal>>()
        assertTrue(f.controller.requestCompaction(before.revision, replies::add))
        val request = f.provider.requests.last()
        assertEquals(before.messages.take(4), request.history)
        assertTrue(request.references.isEmpty()); assertNull(request.workspaceContext.persona)
        f.provider.emit(AiStreamEvent.Completed("Public concise summary")); f.flush()
        assertSame(before, f.controller.contextState)
        assertTrue(f.controller.applyCompaction(replies.single().getOrThrow()))
        assertEquals(setOf(4, 5), f.controller.contextState.selectedHistory)
        assertEquals(before.messages, f.controller.contextState.messages)
        assertEquals(role, f.controller.contextState.workspace.persona)
        assertEquals(2, f.controller.contextState.references.size)
        assertTrue(f.repository.list().isEmpty())
        assertTrue(f.controller.undoCompaction())
        assertEquals(before.selectedHistory, f.controller.contextState.selectedHistory)
        assertEquals(before.references, f.controller.contextState.references)
        assertFalse(f.controller.undoCompaction())
    }

    @Test fun revokedOrForgedCompactionProposalCannotReplaceContext() {
        val f = Fixture(save = false, standalone = true)
        repeat(2) { index ->
            f.controller.submit(AiAction.ASK, "question $index", null)
            f.provider.emit(AiStreamEvent.Completed("answer $index")); f.flush()
        }
        val before = f.controller.contextState
        val replies = mutableListOf<Result<AiCompactionProposal>>()
        assertFalse(f.controller.applyCompaction(AiCompactionProposal(before.revision, "forged")))
        assertTrue(f.controller.requestCompaction(before.revision, replies::add))
        f.provider.emit(AiStreamEvent.Completed("public summary")); f.flush()
        f.generation.invalidate()
        assertFalse(f.controller.applyCompaction(replies.single().getOrThrow()))
        assertSame(before, f.controller.contextState)
        replies.clear()
        assertTrue(f.controller.requestCompaction(before.revision, replies::add))
        f.provider.emit(AiStreamEvent.Completed("late summary"))
        f.controller.newConversation(); f.flush()
        assertTrue(replies.isEmpty())
    }

    @Test fun malformedSummaryLeavesSelectionUntouchedAndStalePreviewCannotStart() {
        val f = Fixture(save = false, standalone = true)
        repeat(2) { index ->
            f.controller.submit(AiAction.ASK, "question $index", null)
            f.provider.emit(AiStreamEvent.Completed("answer $index")); f.flush()
        }
        val before = f.controller.contextState
        val replies = mutableListOf<Result<AiCompactionProposal>>()
        assertTrue(f.controller.requestCompaction(before.revision, replies::add))
        f.provider.emit(AiStreamEvent.Completed("x".repeat(4_097))); f.flush()
        assertTrue(replies.single().isFailure); assertSame(before, f.controller.contextState)
        f.controller.clearContext(before.revision)
        assertFalse(f.controller.requestCompaction(before.revision, replies::add))
    }

    @Test fun workspaceSelectionIsBoundedSentExplicitlyAndClearedOnConversationChange() {
        val f = Fixture(save = false, standalone = true)
        val role = AiPersona("id", "Public role", "", "Use short paragraphs")
        val revision = f.controller.contextState.revision
        assertTrue(f.controller.selectWorkspace(revision, AiWorkspaceContext(role)))
        assertTrue(f.provider.requests.isEmpty())
        assertFalse(f.controller.selectWorkspace(revision, AiWorkspaceContext()))
        f.controller.submit(AiAction.ASK, "public question", null)
        assertEquals(role, f.provider.requests.single().workspaceContext.persona)
        f.controller.newConversation()
        assertNull(f.controller.contextState.workspace.persona)
        f.provider.emit(AiStreamEvent.Completed("late answer")); f.flush()
        assertFalse(f.events.any { it is AiStreamEvent.Completed })
    }

    @Test fun successfulTurnSettlesOnlyAfterOptionalPersistenceCompletes() {
        val f = Fixture(save = true, standalone = true)
        f.controller.submit(AiAction.ASK, "public question", null)
        f.provider.emit(AiStreamEvent.Completed("public answer"))
        f.ui.drain()
        assertTrue(f.events.any { it is AiStreamEvent.Completed })
        assertTrue(f.settled.isEmpty())
        f.worker.drain(); f.ui.drain()
        assertEquals(listOf(true), f.settled)
        assertEquals(1, f.repository.list().size)
    }

    @Test fun failedPersistenceStopsContinuationAndRevokedPersistenceNeverSettles() {
        val f = Fixture(save = true, standalone = true)
        f.store.failWrite = true
        f.controller.submit(AiAction.ASK, "public question", null)
        f.provider.emit(AiStreamEvent.Completed("public answer"))
        f.flush()
        assertEquals(listOf(false), f.settled)
        val revoked = Fixture(save = true, standalone = true)
        revoked.controller.submit(AiAction.ASK, "public question", null)
        revoked.provider.emit(AiStreamEvent.Completed("public answer"))
        revoked.ui.drain()
        revoked.controller.invalidate()
        revoked.flush()
        assertTrue(revoked.settled.isEmpty())
    }

    @Test fun standaloneChatUsesExplicitPolicyWithoutAnEditorAndKeepsHistoryTransientByDefault() {
        val f = Fixture(save = false, standalone = true)
        f.privacy = null
        f.controller.submit(AiAction.ASK, "public question", null)
        assertEquals(1, f.provider.requests.size)
        f.provider.emit(AiStreamEvent.Completed("public answer"))
        f.flush()
        assertTrue(f.events.any { it is AiStreamEvent.Completed })
        assertTrue(f.repository.list().isEmpty())
    }

    @Test fun standaloneBackgroundingRejectsQueuedCompletionAndPersistence() {
        val f = Fixture(save = true, standalone = true)
        f.controller.submit(AiAction.ASK, "public question", null)
        f.provider.emit(AiStreamEvent.Completed("public answer"))
        f.allowed = false
        f.controller.invalidate()
        f.flush()
        assertFalse(f.events.any { it is AiStreamEvent.Completed })
        assertTrue(f.repository.list().isEmpty())
    }

    @Test fun formattedAnswerRetainsSpacesInTheEditorAndNextRequest() {
        val f = Fixture(save = false)
        val answer = "    def example():\n        pass  \n"
        f.controller.submit(AiAction.ASK, "example", null)
        f.provider.emit(AiStreamEvent.Completed(answer))
        f.flush()
        assertEquals(answer, f.controller.consumeResult { true })
        f.controller.submit(AiAction.ASK, "continue", null)
        assertEquals(answer, f.provider.requests.last().history.last().content)
    }

    @Test fun editorRejectionPreservesResultUntilAcceptedOrRevoked() {
        val f = Fixture(save = false)
        f.controller.submit(AiAction.ASK, "question", null)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.flush()
        var warnings = 0
        val warn = { warnings += 1 }
        assertNull(f.controller.consumeResult(onUnconfirmed = warn) {
            assertNull(f.controller.consumeResult(onUnconfirmed = warn) { error("Repeated write") })
            false
        })
        assertEquals(1, warnings)
        assertEquals("answer", f.controller.consumeResult(onUnconfirmed = warn) { true })
        assertEquals(1, warnings)
        assertNull(f.controller.consumeResult { error("duplicate commit") })
    }

    @Test fun successfulEditorCallbackCannotDismissOrConsumeAReplacementTurn() {
        val f = Fixture(save = false)
        f.controller.submit(AiAction.ASK, "question", null)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.flush()
        assertNull(f.controller.consumeResult {
            assertNull(f.controller.consumeResult { error("Duplicate editor write") })
            f.controller.newConversation()
            f.controller.submit(AiAction.ASK, "next", null)
            // Even identical text belongs to a different turn.
            f.provider.emit(AiStreamEvent.Completed("answer"))
            f.flush()
            true
        })
        assertEquals("answer", f.controller.consumeResult { true })
        assertNull(f.controller.consumeResult { error("Replacement replayed") })
    }

    @Test fun revocationInsideSuccessfulEditorCallRetiresTheOriginalPreview() {
        for (revoke in listOf<Fixture.() -> Unit>({ allowed = false }, { contextCurrent = false },
            { generation.invalidate() }, { persistenceEnabled = true })) {
            val f = Fixture(save = false)
            f.controller.submit(AiAction.ASK, "question", null)
            f.provider.emit(AiStreamEvent.Completed("answer"))
            f.flush()
            assertNull(f.controller.consumeResult { f.revoke(); true })
            assertEquals(AiStreamEvent.Cancelled, f.events.last())
            assertNull(f.controller.consumeResult { error("Accepted write replayed") })
        }
    }

    @Test fun rejectedInsertCannotRestoreAnAnswerAfterAConfigurationChangeDuringCommit() {
        val f = Fixture(save = false)
        f.controller.submit(AiAction.ASK, "question", null)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.flush()
        val original = f.profile
        assertNull(f.controller.consumeResult(onUnconfirmed = { error("Stale warning") }) {
            f.profile = original.copy(selectedModel = "other", models = listOf("other"))
            false
        })
        assertEquals(AiStreamEvent.Cancelled, f.events.last())
        f.profile = original
        assertNull(f.controller.consumeResult { error("Revoked result was restored") })
    }

    @Test fun resetDuringInsertCannotCommitAnOldAnswerOrCancelItsReplacement() {
        val f = Fixture(save = false)
        f.controller.submit(AiAction.ASK, "question", null)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.flush()
        assertNull(f.controller.consumeResult(prepareCommit = {
            assertNull(f.controller.consumeResult { error("Reentrant insert") })
            f.controller.newConversation()
            f.controller.submit(AiAction.ASK, "next", null)
            f.provider.emit(AiStreamEvent.Completed("replacement"))
            f.flush()
        }) { error("Old answer reached the editor") })
        assertEquals("replacement", f.controller.consumeResult { true })
    }

    @Test fun losingEligibilityDuringPreparationRevokesThePreviewEvenIfAccessReturns() {
        for (revoke in listOf<Fixture.() -> Unit>({ allowed = false }, { contextCurrent = false }, { generation.invalidate() })) {
            val f = Fixture(save = false)
            f.controller.submit(AiAction.ASK, "question", null)
            f.provider.emit(AiStreamEvent.Completed("answer"))
            f.flush()
            assertNull(f.controller.consumeResult(prepareCommit = { f.revoke() }) { error("Invalidated before commit") })
            assertEquals(AiStreamEvent.Cancelled, f.events.last())
            f.allowed = true
            f.contextCurrent = true
            assertNull(f.controller.consumeResult { error("Old preview became insertable") })
        }
    }

    @Test fun reasoningIsRenderedSeparatelyAndCannotBeConsumedForInsertion() {
        val f = Fixture(save = false)
        f.controller.submit(AiAction.ASK, "public question", null)
        f.provider.emit(AiStreamEvent.Completed("<think>private reasoning</think>public answer"))
        f.flush()

        val completed = f.events.filterIsInstance<AiStreamEvent.Completed>().last()
        assertEquals("public answer", completed.text)
        assertEquals("private reasoning", completed.thinking)
        assertEquals("public answer", f.controller.consumeResult(includeThinking = true) { true })
        assertNull(f.controller.consumeResult { true })
        assertTrue(f.repository.list().isEmpty())
    }

    @Test fun inlineTripleBackticksDoNotExposeReasoningToHistoryOrInsertion() {
        val f = Fixture(save = true)
        val raw = "```xml```\n<think>reason</think>end"
        val expected = "```xml```\nend"
        f.controller.submit(AiAction.ASK, "public question", null)
        f.provider.emit(AiStreamEvent.Completed(raw))
        f.flush()
        assertEquals(expected, f.controller.consumeResult { true })
        assertEquals(expected, f.repository.list().single().messages.last().content)
        assertEquals("reason", f.events.filterIsInstance<AiStreamEvent.Completed>().single().thinking)
    }

    @Test fun providerReasoningFieldStaysOutsideTheDisplayedAndStoredAnswer() {
        val f = Fixture(save = true)
        f.controller.submit(AiAction.ASK, "public question", null)
        f.provider.emit(AiStreamEvent.Delta("public ", "interim reasoning"))
        f.provider.emit(AiStreamEvent.Delta("answer"))
        f.provider.emit(AiStreamEvent.Completed("public answer", "provider reasoning"))
        f.flush()

        val completed = f.events.filterIsInstance<AiStreamEvent.Completed>().single()
        assertEquals("public answer", completed.text)
        assertEquals("provider reasoning", completed.thinking)
        assertEquals("public answer", f.controller.consumeResult(includeThinking = true) { true })
        f.worker.drain(); f.ui.drain()
        assertEquals(listOf("public question", "public answer"),
            f.repository.list().single().messages.map { it.content })
    }

    @Test fun realEditorPrivacyRejectsSubmissionEvenWhenUiEligibilityAllowsIt() {
        val restrictions = PrivacyReason.entries.filter { it != PrivacyReason.NONE }.map {
            SessionPrivacy(false, true, false, it)
        } + listOf(null, SessionPrivacy(true, true, true, PrivacyReason.PASSWORD_FIELD),
            SessionPrivacy(false, false, true, PrivacyReason.EDITOR_REQUEST))
        for (privacy in restrictions) {
            val f = Fixture()
            f.privacy = privacy
            f.controller.submit(AiAction.ASK, "public question", null)
            f.flush()
            assertTrue(f.provider.requests.isEmpty())
            assertTrue((f.events.last() as AiStreamEvent.Failed).error is AiProviderError.Policy)
        }
    }

    @Test fun independentNoSuggestionsDraftReachesProviderWithoutPersonalization() {
        val f = Fixture()
        f.privacy = SessionPrivacy(false, true, false, PrivacyReason.EDITOR_REQUEST,
            predictionsAllowed = false, independentAiAllowed = true)
        f.controller.submit(AiAction.ASK, "public question", null)
        assertEquals(1, f.provider.requests.size)
        assertFalse(checkNotNull(f.privacy).personalizationAllowed)
    }

    @Test fun lateStorageFailureCannotNotifyOrReviveARevokedResult() {
        for (revocation in 0..4) {
            val f = Fixture()
            f.store.failWrite = true
            f.controller.submit(AiAction.ASK, "public question", null)
            f.provider.emit(AiStreamEvent.Completed("public answer"))
            f.ui.drain()
            f.worker.drain()
            when (revocation) {
                0 -> f.controller.invalidate()
                1 -> f.generation.invalidate()
                2 -> f.allowed = false
                3 -> f.contextCurrent = false
                4 -> f.persistenceEnabled = false
            }
            f.ui.drain()
            assertEquals(0, f.storageFailures)
            assertNull(f.controller.consumeResult { true })
            assertTrue(f.repository.list().isEmpty())
        }
    }

    @Test fun rejectedAutomaticListRefreshPreservesTheSavedAnswer() {
        val f = Fixture()
        f.controller.submit(AiAction.ASK, "public question", null)
        f.provider.emit(AiStreamEvent.Completed("public answer"))
        f.ui.drain()
        f.worker.drain()
        f.worker.reject = true
        f.ui.drain()
        assertTrue(f.historyFailed.last())
        assertFalse(f.events.any { it is AiStreamEvent.Failed })
        assertEquals("public answer", f.controller.consumeResult { true })
        assertEquals(1, f.repository.list().size)
    }

    @Test fun editingStillRevokesPendingHistoryWhenNoOutputNeedsClearing() {
        val f = Fixture()
        f.repository.upsert(AiConversation(id = "saved", title = "public chat"))
        f.controller.selectConversation("saved")
        f.worker.drain()
        f.controller.stop()
        f.ui.drain()
        f.controller.submit(AiAction.ASK, "fresh question", null)
        assertNull(f.provider.requests.last().conversationId)
    }

    @Test fun failedSaveOrQueueRejectionPreservesCompletedAnswerForOneInsertion() {
        for (reject in listOf(false, true)) {
            val f = Fixture()
            f.controller.submit(AiAction.ASK, "public question", null)
            f.worker.reject = reject
            f.store.failWrite = !reject
            f.provider.emit(AiStreamEvent.Completed("public answer"))
            f.flush()
            assertFalse(f.events.any { it is AiStreamEvent.Failed })
            assertEquals(1, f.storageFailures)
            assertEquals("public answer", f.controller.consumeResult { true })
            assertNull(f.controller.consumeResult { true })
            assertTrue(f.repository.list().isEmpty())
        }
    }

    @Test fun historyFailureDoesNotCancelAnActiveRequestOrEraseACompletedAnswer() {
        for (completed in listOf(false, true)) {
            val f = Fixture(save = true)
            f.controller.submit(AiAction.ASK, "public question", null)
            if (completed) {
                f.provider.emit(AiStreamEvent.Completed("public answer"))
                f.flush()
            }
            f.worker.reject = true
            f.controller.refreshConversations()
            assertTrue(f.historyFailed.last())
            assertFalse(f.events.any { it is AiStreamEvent.Failed })
            if (!completed) f.provider.emit(AiStreamEvent.Completed("public answer"))
            f.flush()
            assertEquals("public answer", f.controller.consumeResult { true })
        }
    }

    @Test fun repeatedEditingStopsRenderCancellationOnlyOnceAndRejectLateOutput() {
        val f = Fixture(save = false)
        f.controller.submit(AiAction.ASK, "public question", null)
        f.events.clear()
        f.controller.stop()
        repeat(5) { f.controller.stop() }
        f.provider.emit(AiStreamEvent.Completed("late answer"))
        f.flush()
        assertEquals(listOf(AiStreamEvent.Cancelled), f.events)
        assertNull(f.controller.consumeResult { true })
    }

    @Test fun editingAfterAConfigurationFailureClearsTheErrorOnlyOnce() {
        val f = Fixture(save = false)
        f.profile = f.profile.copy(apiKey = "")
        f.controller.submit(AiAction.ASK, "public question", null)
        assertTrue(f.events.last() is AiStreamEvent.Failed)
        f.events.clear()
        repeat(3) { f.controller.stop() }
        assertEquals(listOf(AiStreamEvent.Cancelled), f.events)
    }

    @Test fun failedRenameReportsAStorageOperationWithoutClaimingHistoryLoadingFailed() {
        for (reject in listOf(false, true)) {
            val f = Fixture()
            f.repository.upsert(AiConversation(id = "saved", title = "old"))
            f.worker.reject = reject
            f.store.failWrite = !reject
            f.controller.renameConversation(f.target(), "new")
            f.flush()
            assertFalse(f.events.any { it is AiStreamEvent.Failed })
            assertEquals(1, f.storageFailures)
            assertTrue(f.historyFailed.none { it })
            assertEquals("old", f.repository.list().single().title)
        }
    }

    @Test fun failedHistoryLoadRetainsTheSpecificListFailureStatus() {
        val f = Fixture()
        f.worker.reject = true
        f.controller.refreshConversations()
        assertTrue(f.historyFailed.last())
        assertFalse(f.events.any { it is AiStreamEvent.Failed })
        assertEquals(0, f.storageFailures)
    }

    @Test fun explicitCancelDropsReferencesAndHistoryButEditingStopPreservesSelections() {
        val f = Fixture()
        f.controller.submit(AiAction.ASK, "first", null)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.flush()
        f.controller.addReferences(f.controller.contextState.revision, listOf(AiReference("page"),
            AiReference("import", AiReference.Source.IMPORT)))
        val selected = f.controller.contextState
        f.controller.stop()
        assertSame(selected, f.controller.contextState)
        f.controller.submit(AiAction.ASK, "second", null)
        assertFalse(f.provider.requests.last().history.isEmpty())
        assertEquals(2, f.provider.requests.last().references.size)
        f.provider.emit(AiStreamEvent.Completed("late"))
        f.controller.cancelRequest()
        f.flush()
        assertNull(f.controller.consumeResult { true })
        assertTrue(f.controller.contextState.revision > selected.revision)
        assertFalse(f.controller.includeHistory(selected.revision, 0, true))
        f.controller.stop()
        f.controller.submit(AiAction.ASK, "edited question", null)
        assertTrue(f.provider.requests.last().references.isEmpty())
        assertTrue(f.provider.requests.last().history.isEmpty())
        assertEquals(2, f.controller.contextState.messages.size)
    }

    @Test fun switchingModelsCannotInterruptPersistenceOrReplaceADeferredNewChat() {
        for (failed in listOf(false, true)) {
            val f = Fixture()
            f.profile = f.profile.copy(models = listOf("fixture-model", "other-model"))
            f.store.failWrite = failed
            f.controller.submit(AiAction.ASK, "question", null)
            f.provider.emit(AiStreamEvent.Completed("answer"))
            f.ui.drain()
            var started = false
            fun checkBlocked(state: AiConversationSaveState) {
                assertEquals(state, f.saves.last())
                assertFalse(f.controller.selectModel("other-model"))
                assertFalse(started)
                assertEquals(2, f.controller.contextState.messages.size)
            }
            checkBlocked(AiConversationSaveState.SAVING)
            f.controller.newConversation { started = true }
            checkBlocked(AiConversationSaveState.WAITING)
            f.flush()
            if (failed) {
                checkBlocked(AiConversationSaveState.UNSAVED)
                assertEquals("answer", f.controller.consumeResult { true })
                f.controller.newConversation { started = true }
            } else assertEquals(2, f.repository.list().single().messages.size)
            assertTrue(started)
            assertTrue(f.controller.selectModel("other-model"))
        }
    }

    @Test fun quickModelSwitchClearsOldContextAndPendingCompletionWithoutChangingDefault() {
        val f = Fixture(save = false)
        f.profile = f.profile.copy(models = listOf("fixture-model", "other-model"))
        f.controller.submit(AiAction.ASK, "old prompt", null)
        f.provider.emit(AiStreamEvent.Completed("old answer"))
        assertTrue(f.controller.selectModel("other-model"))
        f.flush()
        assertNull(f.controller.consumeResult { true })
        f.controller.submit(AiAction.ASK, "fresh prompt", null)
        val request = f.provider.requests.last()
        assertEquals("other-model", request.model)
        assertTrue(request.history.isEmpty())
        assertNull(request.conversationId)
        assertEquals("fixture-model", f.profile.selectedModel)
        f.controller.newConversation()
        f.controller.submit(AiAction.ASK, "another chat", null)
        assertEquals("other-model", f.provider.requests.last().model)
        f.controller.invalidate()
        f.controller.submit(AiAction.ASK, "reopened", null)
        assertEquals("fixture-model", f.provider.requests.last().model)
    }

    @Test fun newChatDropsPendingOutputAndHistoryWhileUnknownOrRestrictedModelSelectionFails() {
        val f = Fixture(save = false)
        f.profile = f.profile.copy(models = listOf("fixture-model", "other-model"))
        f.controller.submit(AiAction.ASK, "first", null)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.flush()
        f.controller.submit(AiAction.ASK, "continue", null)
        f.provider.emit(AiStreamEvent.Completed("late"))
        f.controller.newConversation()
        f.flush()
        assertNull(f.controller.consumeResult { true })
        assertFalse(f.controller.selectModel("unknown"))
        f.allowed = false
        assertFalse(f.controller.selectModel("other-model"))
        f.allowed = true
        f.controller.submit(AiAction.ASK, "new", null)
        assertTrue(f.provider.requests.last().history.isEmpty())
        assertNull(f.provider.requests.last().conversationId)
    }

    @Test fun changingProviderOrModelRevokesOldResultHistoryAndQueuedPersistence() {
        val f = Fixture()
        f.controller.submit(AiAction.ASK, "first", null)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.ui.drain()
        f.profile = f.profile.copy(id = "second", models = listOf("second-model"), selectedModel = "second-model")
        f.worker.drain()
        assertNull(f.controller.consumeResult { true })
        assertTrue(f.repository.list().isEmpty())
        f.controller.submit(AiAction.ASK, "new", null)
        assertTrue(f.provider.requests.last().history.isEmpty())
        assertNull(f.provider.requests.last().conversationId)
        f.provider.emit(AiStreamEvent.Completed("late"))
        f.profile = f.profile.copy(apiKey = "replacement-key")
        f.flush()
        assertNull(f.controller.consumeResult { true })
    }

    @Test fun disablingPersistenceWithoutAnObserverCannotSendPreviouslySelectedHistory() {
        for (refresh in listOf(false, true)) {
            val f = Fixture()
            f.controller.submit(AiAction.ASK, "first", null)
            f.provider.emit(AiStreamEvent.Completed("answer"))
            f.flush()
            f.persistenceEnabled = false
            if (refresh) f.controller.refreshConversations()
            f.controller.submit(AiAction.ASK, "new", null)
            assertNull(f.provider.requests.last().conversationId)
            assertTrue(f.provider.requests.last().history.isEmpty())
        }
    }

    @Test fun disablingPersistenceDropsPendingHistoryAndCompletionWithoutAnObserver() {
        val f = Fixture()
        f.repository.upsert(AiConversation(id = "saved", title = "fixture",
            messages = listOf(AiMessage(AiRole.USER, "old"))))
        f.controller.selectConversation("saved")
        f.worker.drain()
        f.persistenceEnabled = false
        f.ui.drain()
        f.controller.submit(AiAction.ASK, "new", null)
        assertTrue(f.provider.requests.last().history.isEmpty())
        f.persistenceEnabled = true
        f.controller.submit(AiAction.ASK, "another", null)
        f.provider.emit(AiStreamEvent.Completed("late"))
        f.persistenceEnabled = false
        f.flush()
        assertNull(f.controller.consumeResult { true })
        assertEquals(1, f.repository.list().size)
    }

    @Test fun queuedCompletionCannotReachAnotherEditorOrPersistAfterInvalidation() {
        val f = Fixture()
        f.controller.submit(AiAction.ASK, "fixture", null)
        f.provider.emit(AiStreamEvent.Completed("old"))
        f.controller.invalidate()
        f.ui.drain(); f.worker.drain(); f.ui.drain()
        assertNull(f.controller.consumeResult { true })
        assertTrue(f.repository.list().isEmpty())
        assertFalse(f.events.any { it is AiStreamEvent.Completed })
    }

    @Test fun selectedHistoryContinuesTheSameConversationAndCanBeDeleted() {
        val f = Fixture()
        f.controller.submit(AiAction.ASK, "first", null)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.flush()
        val id = f.repository.list().single().id
        f.controller.newConversation()
        f.controller.selectConversation(id)
        f.flush()
        f.controller.recentHistory(f.controller.contextState.revision)
        f.controller.submit(AiAction.ASK, "follow up", null)
        assertEquals(id, f.provider.requests.last().conversationId)
        assertEquals(listOf("first", "answer"), f.provider.requests.last().history.map { it.content })
        f.provider.emit(AiStreamEvent.Completed("second answer"))
        f.flush()
        assertEquals(4, f.repository.list().single().messages.size)
        f.controller.deleteConversation(f.target())
        f.flush()
        assertTrue(f.repository.list().isEmpty())
        assertNull(f.controller.consumeResult { true })
    }

    @Test fun loadedConversationContinuesWithRecentHistoryWithoutAnExtraContextAction() {
        val f = Fixture()
        f.repository.upsert(AiConversation(id = "saved", title = "fixture", messages = listOf(
            AiMessage(AiRole.USER, "earlier question"), AiMessage(AiRole.ASSISTANT, "earlier answer"),
        )))
        f.controller.selectConversation("saved")
        f.flush()

        f.controller.submit(AiAction.ASK, "follow up", null)

        assertEquals("saved", f.provider.requests.last().conversationId)
        assertEquals(listOf("earlier question", "earlier answer"),
            f.provider.requests.last().history.map { it.content })
    }

    @Test fun failedDeleteKeepsTheSelectedConversationAvailable() {
        val f = Fixture()
        val conversation = AiConversation(id = "saved", title = "fixture", messages = listOf(
            AiMessage(AiRole.USER, "question"), AiMessage(AiRole.ASSISTANT, "answer"),
        ))
        f.repository.upsert(conversation)
        f.controller.selectConversation(conversation.id)
        f.flush()
        f.store.failWrite = true

        f.controller.deleteConversation(f.target())
        f.flush()
        f.controller.submit(AiAction.ASK, "follow up", null)

        assertEquals(listOf(conversation), f.repository.list())
        assertEquals(conversation.id, f.provider.requests.last().conversationId)
        assertEquals(listOf("question", "answer"), f.provider.requests.last().history.map { it.content })
    }

    @Test fun selectedResponseSectionsAreValidatedAndConsumedOnce() {
        val f = Fixture()
        f.controller.submit(AiAction.ASK, "question", null)
        f.provider.emit(AiStreamEvent.Completed("first\n\nsecond\n\nthird"))
        f.flush()
        val response = "first\n\nsecond\n\nthird"

        assertNull(f.controller.consumeResult(displayedResult = response, selectedSections = listOf(0, 3)) { true })
        assertEquals("first\n\nthird",
            f.controller.consumeResult(displayedResult = response, selectedSections = listOf(2, 0, 2)) { true })
        assertNull(f.controller.consumeResult(displayedResult = response, selectedSections = listOf(0)) { true })
    }

    @Test fun clearingDataBeforeQueuedSaveCannotResurrectAConversation() {
        val f = Fixture()
        f.controller.submit(AiAction.PLAN, "goal", null)
        f.provider.emit(AiStreamEvent.Completed("steps"))
        f.ui.drain()
        f.generation.invalidate()
        f.repository.clear()
        f.worker.drain(); f.ui.drain()
        assertTrue(f.repository.list().isEmpty())
        assertNull(f.controller.consumeResult { true })
    }

    @Test fun continuedConversationPreservesMessagesExcludedFromNetworkContext() {
        val f = Fixture()
        val history = List(AiLimits.MAX_HISTORY_MESSAGES) { index ->
            AiMessage(if (index % 2 == 0) AiRole.USER else AiRole.ASSISTANT, "fixture $index")
        }
        f.repository.upsert(AiConversation(id = "saved", title = "fixture", messages = history))
        f.controller.selectConversation("saved")
        f.flush()
        f.controller.recentHistory(f.controller.contextState.revision)
        f.controller.submit(AiAction.ASK, "follow up", null)
        assertEquals(12, f.provider.requests.last().history.size)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.flush()
        val saved = f.repository.list().single().messages
        assertEquals(AiLimits.MAX_HISTORY_MESSAGES, saved.size)
        assertEquals(history.drop(2), saved.dropLast(2))
        assertEquals(listOf("follow up", "answer"), saved.takeLast(2).map { it.content })
    }

    @Test fun restrictedSessionNeverStartsProviderAndRevokesVisibleResult() {
        val f = Fixture()
        f.allowed = false
        f.controller.submit(AiAction.TRANSLATE, "text", "English")
        assertTrue(f.provider.requests.isEmpty())
        f.allowed = true
        f.controller.submit(AiAction.ASK, "fixture", null)
        f.provider.emit(AiStreamEvent.Completed("response"))
        f.flush()
        f.allowed = false
        assertNull(f.controller.consumeResult { true })
    }

    @Test fun invalidTerminalOutputIsRejectedBeforeItBecomesInsertable() {
        for (text in listOf("", " ", "x".repeat(AiLimits.MAX_OUTPUT_CHARS + 1))) {
            val f = Fixture()
            f.controller.submit(AiAction.ASK, "fixture", null)
            f.provider.emit(AiStreamEvent.Completed(text))
            f.flush()
            assertNull(f.controller.consumeResult { true })
            assertTrue(f.events.last() is AiStreamEvent.Failed)
            assertFalse(f.events.any { it is AiStreamEvent.Completed })
            assertTrue(f.repository.list().isEmpty())
        }
    }

    @Test fun defaultOffPersistenceStillAllowsTransientFollowUpAndOneTimeInsertion() {
        val f = Fixture(save = false)
        f.controller.submit(AiAction.ASK, "fixture", null)
        f.provider.emit(AiStreamEvent.Completed("response"))
        f.flush()
        assertEquals("response", f.controller.consumeResult { true })
        assertNull(f.controller.consumeResult { true })
        assertTrue(f.repository.list().isEmpty())
        f.controller.submit(AiAction.ASK, "continue", null)
        assertEquals(2, f.provider.requests.last().history.size)
    }

    @Test fun refreshingHistoryWithoutPersistenceKeepsTheTransientConversationAndResult() {
        val f = Fixture(save = false)
        f.controller.submit(AiAction.ASK, "first", null)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.flush()
        f.controller.refreshConversations()
        f.flush()
        assertEquals("answer", f.controller.consumeResult { true })
        f.controller.submit(AiAction.ASK, "continue", null)
        assertEquals(listOf("first", "answer"), f.provider.requests.last().history.map { it.content })
    }

    @Test fun refreshingHistoryWithoutPersistenceDoesNotCancelAnActiveRequest() {
        val f = Fixture(save = false)
        f.controller.submit(AiAction.ASK, "fixture", null)
        f.controller.refreshConversations()
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.flush()
        assertEquals("answer", f.controller.consumeResult { true })
    }

    @Test fun settingsInvalidationClearsSelectedConversationWithoutDeletingFromThePanel() {
        val f = Fixture()
        f.controller.submit(AiAction.ASK, "fixture", null)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.flush()
        val id = f.repository.list().single().id
        f.controller.selectConversation(id)
        f.flush()
        f.persistenceEnabled = false
        f.controller.invalidate()
        f.controller.refreshConversations()
        f.flush()
        assertEquals(id, f.repository.list().single().id)
        f.controller.submit(AiAction.ASK, "new", null)
        assertNull(f.provider.requests.last().conversationId)
    }

    @Test fun lateConversationLoadCannotReplaceANewChat() {
        val f = Fixture()
        f.repository.upsert(AiConversation(id = "saved", title = "fixture"))
        f.controller.selectConversation("saved")
        f.worker.drain()
        f.controller.newConversation()
        f.ui.drain()
        f.controller.submit(AiAction.ASK, "new", null)
        assertNull(f.provider.requests.last().conversationId)
    }

    @Test fun conversationTitleDoesNotSplitASupplementaryCharacterAtTheLimit() {
        val f = Fixture()
        val prefix = "x".repeat(AiLimits.MAX_TITLE_CHARS - 1)
        f.controller.submit(AiAction.ASK, prefix + "\uD83D\uDE00", null)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.flush()
        assertEquals(prefix, f.repository.list().single().title)
        assertEquals("answer", f.controller.consumeResult { true })
    }

    @Test fun loadedConversationContinuesWithRecentHistoryAndPageReferencesStayTransient() {
        val f = Fixture()
        f.repository.upsert(AiConversation(id = "saved", title = "name", messages = listOf(
            AiMessage(AiRole.USER, "old question"), AiMessage(AiRole.ASSISTANT, "old answer"))))
        f.controller.selectConversation("saved")
        f.flush()
        assertEquals(setOf(0, 1), f.controller.contextState.selectedHistory)
        f.controller.addReferences(f.controller.contextState.revision, listOf(AiReference("selected public page")))
        f.controller.submit(AiAction.ASK, "new question", null)
        val sent = f.provider.requests.last()
        assertEquals(listOf("old question", "old answer"), sent.history.map { it.content })
        assertEquals(listOf("selected public page"), sent.references.map { it.text })
        f.provider.emit(AiStreamEvent.Completed("new answer"))
        f.flush()
        assertEquals(listOf("old question", "old answer", "new question", "new answer"),
            f.repository.list().single().messages.map { it.content })
        f.controller.newConversation()
        assertTrue(f.controller.contextState.references.isEmpty())
    }

    @Test fun deselectingContextCancelsGenerationAndCannotReviveItsResult() {
        val f = Fixture()
        f.controller.addReferences(f.controller.contextState.revision, listOf(AiReference("public page")))
        f.controller.submit(AiAction.ASK, "question", null)
        f.provider.emit(AiStreamEvent.Completed("old answer"))
        f.controller.clearContext(f.controller.contextState.revision)
        f.flush()
        assertNull(f.controller.consumeResult { true })
        assertTrue(f.repository.list().isEmpty())
    }

    @Test fun renameUsesExistingFormatAndQueuedRenameCannotResurrectDeletedOrClearedHistory() {
        val f = Fixture()
        f.repository.upsert(AiConversation(id = "saved", title = "old"))
        f.controller.renameConversation(f.target(), "new")
        f.flush()
        assertEquals("new", f.repository.list().single().title)
        f.controller.renameConversation(f.target(), "late")
        f.controller.deleteConversation(f.target())
        f.flush()
        assertTrue(f.repository.list().isEmpty())
        f.repository.upsert(AiConversation(id = "saved", title = "old"))
        f.controller.renameConversation(f.target(), "late")
        f.generation.invalidate()
        f.repository.clear()
        f.flush()
        assertTrue(f.repository.list().isEmpty())
    }

    @Test fun renamingRefreshesTheListWithoutEnteringLoadingState() {
        val f = Fixture()
        f.repository.upsert(AiConversation(id = "saved", title = "old"))
        f.controller.renameConversation(f.target(), "new")
        f.flush()
        assertEquals("new", f.summaries.single().title)
        assertTrue(f.historyLoading.none { it })
        f.controller.refreshConversations()
        assertTrue(f.historyLoading.last())
        f.flush()
        assertFalse(f.historyLoading.last())
    }

    @Test fun pageRevocationRejectsCompletionAndPersistenceBeforeUiObserverRuns() {
        for (completed in listOf(false, true)) {
            val f = Fixture()
            f.controller.addReferences(f.controller.contextState.revision, listOf(AiReference("public page")))
            f.controller.submit(AiAction.ASK, "question", null)
            f.provider.emit(AiStreamEvent.Completed("old answer"))
            if (completed) f.ui.drain()
            f.contextCurrent = false
            f.flush()
            assertNull(f.controller.consumeResult { true })
            assertTrue(f.repository.list().isEmpty())
        }
    }

    internal class Fixture(save: Boolean = true, standalone: Boolean = false, val store: MemoryStore = MemoryStore(),
        val repository: AiConversationRepository = AiConversationRepository(store),
        render: (AiStreamEvent) -> Unit = {}, renderConversation: (AiConversation?) -> Unit = {},
        renderContext: (AiContextState) -> Unit = {},
        localModels: dev.zeroinput.ime.localmodel.LocalModels? = null,
        referencesCurrent: () -> Boolean = { true }) {
        val worker = Queue()
        val ui = Queue()
        val provider = Provider()
        val generation = AiDataGeneration()
        var conflicts = 0
        var listConflicts = 0
        val saves = mutableListOf<AiConversationSaveState>()
        fun target() = repository.listSummaries().single()
        var allowed = true
        var privacy: SessionPrivacy? = SessionPrivacy(false, true, true, PrivacyReason.NONE)
        var contextCurrent = true
        var persistenceEnabled = save
        val events = mutableListOf<AiStreamEvent>()
        var summaries = emptyList<AiConversationSummary>()
        val historyLoading = mutableListOf<Boolean>()
        val historyFailed = mutableListOf<Boolean>()
        val settled = mutableListOf<Boolean>()
        var storageFailures = 0
        var profile = AiProviderProfile(
            id = "fixture",
            name = "Fixture",
            endpoint = "https://provider.example/v1/chat/completions",
            apiKey = "fixture-key",
            models = listOf("fixture-model"),
            selectedModel = "fixture-model",
        )
        val controller = AiWorkbenchController(AiCoordinator(provider), repository, worker,
            {
                AiConfiguration(
                    enabled = true,
                    networkAllowed = true,
                    saveConversations = persistenceEnabled,
                    providers = listOf(profile),
                    selectedProviderId = profile.id,
                )
            },
            generation, { ui.execute(it); true }, { allowed }, { events += it; render(it) }, { summaries = it }, renderConversation,
            generationPolicy = { config ->
                if (standalone) AiStandalonePolicy.generationPolicy(config, allowed)
                else AiEditorPolicy.generationPolicy(config.enabled, config.networkAllowed, privacy)
            },
            renderContext = renderContext, localModels = localModels, localEnabled = { localModels != null },
            localConversations = localModels?.let { AiConversationRepository(MemoryStore()) },
            renderHistoryStatus = { _, loading, failed -> historyLoading += loading; historyFailed += failed },
            contextCurrent = { contextCurrent && referencesCurrent() }, storageFailed = { storageFailures++ },
            conversationConflict = { conflicts++ }, listConflict = { listConflicts++ },
            renderSaveState = { saves += it }, turnSettled = { settled += it })
        fun flush() { repeat(3) { ui.drain(); worker.drain() }; ui.drain() }
    }
    internal class Queue : Executor {
        var reject = false
        val pending = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) {
            if (reject) throw java.util.concurrent.RejectedExecutionException()
            pending.add(command)
        }
        fun drain() { while (pending.isNotEmpty()) pending.removeFirst().run() }
    }
    internal class Provider : AiProvider {
        val requests = mutableListOf<AiRequest>()
        var cancellations = 0
        lateinit var listener: (AiStreamEvent) -> Unit
        override fun stream(request: AiRequest, listener: (AiStreamEvent) -> Unit): AiRequestHandle {
            requests += request
            this.listener = listener
            return object : AiRequestHandle { override fun cancel() { cancellations++ } }
        }
        fun emit(event: AiStreamEvent) = listener(event)
    }
    internal class MemoryStore : EncryptedStore {
        var failWrite = false
        var writes = 0
        private var bytes: ByteArray? = null
        override fun read() = bytes?.copyOf()
        override fun write(plaintext: ByteArray) {
            if (failWrite) throw java.io.IOException("Public fixture failure")
            writes++
            bytes = plaintext.copyOf()
        }
        override fun delete(deleteKey: Boolean) { bytes = null }
    }
}
