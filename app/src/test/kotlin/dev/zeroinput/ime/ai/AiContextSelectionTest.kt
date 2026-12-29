package dev.zeroinput.ime.ai

import dev.zeroinput.ai.api.*
import org.junit.Assert.*
import org.junit.Test

class AiContextSelectionTest {
    @Test fun reopeningOrChoosingRecentWarnsWhenOnlyTheLastAnswerFits() {
        val selection = AiContextSelection()
        for (local in listOf(false, true)) {
            val limit = if (local) LocalTextRequest.MAX_HISTORY_CHARS else AiReference.MAX_CONTEXT_CHARS
            val answer = AiMessage(AiRole.ASSISTANT, "a".repeat(limit - 4))
            val pair = listOf(AiMessage(AiRole.USER, "q".repeat(10)), answer)
            selection.reset(pair, includeRecent = true, localMode = local)
            assertEquals(listOf(answer), selection.history())
            assertTrue(selection.state.latestTurnOmitted)
            assertTrue(selection.clear(selection.state.revision))
            assertFalse(selection.state.latestTurnOmitted)
            assertTrue(selection.recent(selection.state.revision))
            assertTrue(selection.state.latestTurnOmitted)

            selection.reset(listOf(AiMessage(AiRole.USER, "q".repeat(4)), answer), includeRecent = true)
            assertFalse(selection.state.latestTurnOmitted)
            assertTrue(selection.include(selection.state.revision, 0, false))
            assertEquals(listOf(answer), selection.history())
            assertFalse(selection.state.latestTurnOmitted)
        }
    }

    @Test fun automaticSelectionWarnsEvenIfTheAnswerAloneExceedsTheBudget() {
        val selection = AiContextSelection()
        val pair = listOf(AiMessage(AiRole.USER, "q"), AiMessage(AiRole.SYSTEM, "ignored"),
            AiMessage(AiRole.ASSISTANT, "a".repeat(AiReference.MAX_CONTEXT_CHARS + 1)))
        selection.reset(pair, includeRecent = true)
        assertTrue(selection.history().isEmpty())
        assertTrue(selection.state.latestTurnOmitted)
    }

    @Test fun localSelectionHonorsTheRequestBudgetWithoutDiscardingEarlierChoices() {
        val selection = AiContextSelection()
        val first = listOf(AiMessage(AiRole.USER, "x".repeat(4095)), AiMessage(AiRole.ASSISTANT, "a"))
        val next = listOf(AiMessage(AiRole.USER, "b"), AiMessage(AiRole.ASSISTANT, "c"))
        selection.reset(first, includeRecent = true, localMode = true)
        val full = selection.state
        assertEquals(LocalTextRequest.MAX_HISTORY_CHARS, full.characterLimit)
        assertEquals(full.characterLimit, full.characterCount)
        selection.append(first + next, 0)
        assertTrue(selection.state.latestTurnOmitted)
        assertEquals(first, selection.history())
        assertFalse(selection.include(selection.state.revision, 2, true))
        assertFalse(selection.recent(full.revision))
        assertTrue(selection.recent(selection.state.revision))
        assertFalse(selection.state.latestTurnOmitted)
        assertEquals((first + next).takeLast(3), selection.history())
        assertTrue(selection.clear(selection.state.revision))
        assertEquals(4096, selection.state.characterLimit)
        assertTrue(selection.history().isEmpty())
        selection.reset(first + next, includeRecent = true)
        assertEquals(3, selection.history().size)
        assertFalse(selection.include(selection.state.revision, 0, true))
        selection.reset(first + next, includeRecent = true, localMode = false)
        assertEquals(AiReference.MAX_CONTEXT_CHARS, selection.state.characterLimit)
        assertEquals(first + next, selection.history())
    }

    @Test fun localHistoryRejectsUnrelatedContextAndKeepsTheDraftBudgetSeparate() {
        val selection = AiContextSelection()
        selection.reset(localMode = true)
        val revision = selection.state.revision
        assertFalse(selection.add(revision, listOf(AiReference("page"))))
        assertFalse(selection.workspace(revision, AiWorkspaceContext()))
        assertFalse(selection.restore(revision, AiContextState()))
        val pair = listOf(AiMessage(AiRole.USER, "x".repeat(4096)), AiMessage(AiRole.ASSISTANT, "answer"))
        selection.append(pair, 0)
        assertTrue(selection.state.latestTurnOmitted)
        assertTrue(selection.history().isEmpty())
        assertEquals(pair, selection.state.messages)
        assertTrue(selection.include(selection.state.revision, 0, true))
        val request = LocalTextRequest("fixture", AiAction.ASK, "q".repeat(4096), selection.history())
        assertEquals(4096, request.history.single().content.length)
    }

    @Test fun fullSelectionKeepsChosenHistoryAndFlagsMissingLatestTurnUntilReselected() {
        val selection = AiContextSelection()
        val messages = mutableListOf<AiMessage>()
        repeat(8) { index ->
            messages += AiMessage(AiRole.USER, "question $index")
            messages += AiMessage(AiRole.ASSISTANT, "answer $index")
            selection.append(messages, 0)
            assertEquals(index >= 6, selection.state.latestTurnOmitted)
            assertEquals(messages.take(12), selection.history())
        }
        assertTrue(selection.recent(selection.state.revision))
        assertFalse(selection.state.latestTurnOmitted)
        assertEquals(messages.takeLast(12), selection.history())
    }

    @Test fun incompleteAppendKeepsOnlyValidPreviouslySelectedHistory() {
        for (size in 0..1) {
            val selection = AiContextSelection()
            selection.reset(listOf(AiMessage(AiRole.USER, "first"), AiMessage(AiRole.ASSISTANT, "second")), true)
            val messages = listOf(AiMessage(AiRole.ASSISTANT, "second")).take(size)
            selection.append(messages, 1)
            assertTrue(selection.state.selectedHistory.all { it in messages.indices })
            assertEquals(messages, selection.history())
        }
    }

    @Test fun completeAppendSelectsTheNewPairWhileRebasingOldSelections() {
        val selection = AiContextSelection()
        val old = listOf(AiMessage(AiRole.USER, "first"), AiMessage(AiRole.ASSISTANT, "second"))
        selection.reset(old, true)
        val messages = old.takeLast(1) + listOf(AiMessage(AiRole.USER, "next"), AiMessage(AiRole.ASSISTANT, "answer"))
        selection.append(messages, 1)
        assertEquals(setOf(0, 1, 2), selection.state.selectedHistory)
        assertEquals(messages, selection.history())
    }

    @Test fun characterBudgetCanExcludeTheFirstPairEvenWithFreeMessageSlots() {
        val selection = AiContextSelection()
        selection.add(selection.state.revision, listOf(AiReference("r".repeat(4096))))
        selection.workspace(selection.state.revision, AiWorkspaceContext(AiPersona("id", "Role", "", "Concise")))
        val messages = listOf(AiMessage(AiRole.USER, "ask"), AiMessage(AiRole.ASSISTANT, "a".repeat(12_288)))
        selection.append(messages, 0)
        assertTrue(selection.state.latestTurnOmitted)
        assertTrue(selection.history().isEmpty())
        selection.remove(selection.state.revision, 0)
        assertTrue(selection.state.latestTurnOmitted)
        selection.recent(selection.state.revision)
        assertFalse(selection.state.latestTurnOmitted)
        assertEquals(messages, selection.history())
    }

    @Test fun workspaceSharesRecentHistoryBudgetAndClearRemovesAllSelectedSources() {
        val selection = AiContextSelection()
        selection.reset(listOf(AiMessage(AiRole.USER, "x".repeat(16_380)), AiMessage(AiRole.ASSISTANT, "new")))
        assertTrue(selection.workspace(selection.state.revision, AiWorkspaceContext(AiPersona("id", "Role", "", "Concise"))))
        assertTrue(selection.recent(selection.state.revision))
        assertEquals(listOf("new"), selection.history().map { it.content })
        val revision = selection.state.revision
        assertFalse(selection.include(revision, 0, true))
        assertTrue(selection.clear(revision))
        assertEquals(0, selection.state.characterCount)
        assertNull(selection.state.workspace.persona)
    }

    @Test fun recentSkipsSystemMessagesWithoutSpendingMessageOrCharacterBudget() {
        val selection = AiContextSelection()
        selection.reset(listOf(AiMessage(AiRole.USER, "earlier")) +
            List(12) { AiMessage(AiRole.SYSTEM, "ignored") } + AiMessage(AiRole.ASSISTANT, "latest"))
        assertTrue(selection.recent(selection.state.revision))
        assertEquals(listOf("earlier", "latest"), selection.history().map { it.content })
    }

    @Test fun recentKeepsContiguousEligibleSuffixWithinCombinedBudgetAndRejectsStaleRevision() {
        val selection = AiContextSelection()
        selection.reset(listOf(AiMessage(AiRole.USER, "old"),
            AiMessage(AiRole.ASSISTANT, "x".repeat(12_288)), AiMessage(AiRole.USER, "new")))
        selection.add(selection.state.revision, listOf(AiReference("r".repeat(4096))))
        val stale = selection.state.revision
        assertTrue(selection.recent(stale))
        assertEquals(listOf("new"), selection.history().map { it.content })
        assertFalse(selection.recent(stale))
    }

    @Test fun openingHistorySelectsNothingAndExplicitSelectionKeepsChronologicalOrder() {
        val selection = AiContextSelection()
        selection.reset(listOf(AiMessage(AiRole.USER, "first"), AiMessage(AiRole.ASSISTANT, "second")))
        assertTrue(selection.history().isEmpty())
        assertTrue(selection.include(selection.state.revision, 1, true))
        assertTrue(selection.include(selection.state.revision, 0, true))
        assertEquals(listOf("first", "second"), selection.history().map { it.content })
        assertTrue(selection.include(selection.state.revision, 0, false))
        assertEquals(listOf("second"), selection.history().map { it.content })
        assertEquals(2, selection.state.messages.size)
    }

    @Test fun explicitlyOpenedConversationSelectsOnlyItsBoundedRecentSuffix() {
        val selection = AiContextSelection()
        val messages = List(AiLimits.MAX_HISTORY_MESSAGES) { index ->
            AiMessage(if (index % 2 == 0) AiRole.USER else AiRole.ASSISTANT, "turn $index")
        }

        selection.reset(messages, includeRecent = true)

        assertEquals(messages.takeLast(AiReference.MAX_CONTEXT_MESSAGES).map { it.content },
            selection.history().map { it.content })
        assertEquals(messages.size, selection.state.messages.size)
    }

    @Test fun staleCheckboxCannotChangeAnotherConversation() {
        val selection = AiContextSelection()
        selection.reset(listOf(AiMessage(AiRole.USER, "first")))
        val stale = selection.state.revision
        selection.reset(listOf(AiMessage(AiRole.USER, "new")))
        assertFalse(selection.include(stale, 0, true))
        assertFalse(selection.add(stale, listOf(AiReference("old page"))))
        assertTrue(selection.history().isEmpty())
        assertTrue(selection.state.references.isEmpty())
    }

    @Test fun oversizedCombinedContextRejectsEntireChangeAndDoesNotSilentlyTruncate() {
        val selection = AiContextSelection()
        selection.reset(listOf(AiMessage(AiRole.USER, "h".repeat(12_288))))
        assertTrue(selection.include(selection.state.revision, 0, true))
        assertTrue(selection.add(selection.state.revision, listOf(AiReference("r".repeat(4096)))))
        val before = selection.state
        assertFalse(selection.add(before.revision, listOf(AiReference("extra"))))
        assertSame(before, selection.state)
        assertEquals(16_384, selection.state.characterCount)
    }

    @Test fun duplicateReferencesAreDeduplicatedAndPageRevocationKeepsExplicitImports() {
        val selection = AiContextSelection()
        selection.add(selection.state.revision, listOf(AiReference("page"), AiReference("page"),
            AiReference("import", AiReference.Source.IMPORT)))
        assertEquals(2, selection.state.references.size)
        assertTrue(selection.clearPages())
        assertEquals(listOf("import"), selection.state.references.map { it.text })
    }

    @Test fun systemMessagesAndTooManySelectionsCannotBecomeContext() {
        val selection = AiContextSelection()
        selection.reset(listOf(AiMessage(AiRole.SYSTEM, "untrusted instruction")))
        assertFalse(selection.include(selection.state.revision, 0, true))
        assertFalse(selection.add(selection.state.revision, List(17) { AiReference("block $it") }))
    }
}
