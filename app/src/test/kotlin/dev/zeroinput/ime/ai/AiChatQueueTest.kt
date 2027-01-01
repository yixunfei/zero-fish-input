package dev.zeroinput.ime.ai

import dev.zeroinput.ai.api.*
import org.junit.Assert.*
import org.junit.Test

class AiChatQueueTest {
    private val posted = mutableListOf<() -> Unit>()
    private val sent = mutableListOf<String>()
    private var ready = true
    private var focused = true
    private var cancellations = 0
    private var entries = emptyList<AiChatQueue.Message>()
    private val queue = AiChatQueue({ ready }, { posted.add(it); true }, { sent += it.text },
        { cancellations++ }, { focused }) { values, _ -> entries = values }
    private fun message(text: String) = AiChatQueue.Message(AiAction.ASK, text, null)

    @Test fun temporaryFocusLossPausesACompletedOrScheduledTurnWithoutDiscardingItsFollowUp() {
        for (scheduled in listOf(false, true)) {
            sent.clear()
            assertTrue(queue.send(message("first")))
            assertTrue(queue.send(message("later")))
            queue.answered()
            if (scheduled) queue.completed()
            focused = false
            if (scheduled) posted.removeAt(0)() else queue.completed()
            assertTrue(queue.paused)
            assertFalse(queue.busy)
            assertFalse(queue.retry(0))
            assertNull(queue.remove(0))
            assertFalse(queue.send(message("new"), interrupt = true))
            assertEquals(listOf("later"), entries.map { it.text })
            focused = true
            assertTrue(posted.isEmpty())
            assertEquals(listOf("first"), sent)
            assertTrue(queue.retry(0))
            assertEquals(listOf("first", "later"), sent)
            queue.completed()
        }
        assertEquals(0, cancellations)
    }

    @Test fun aDialogDuringFailurePreservesTheActiveQuestionUnlessTheSessionIsRevoked() {
        for (revoked in listOf(false, true)) {
            focused = true
            assertTrue(queue.send(message("first")))
            assertTrue(queue.send(message("later")))
            focused = false
            ready = !revoked
            queue.failed()
            assertEquals(!revoked, queue.paused)
            if (revoked) assertTrue(entries.isEmpty())
            else assertEquals(listOf("first", "later"), entries.map { it.text })
            queue.clear()
        }
    }

    @Test fun regainingFocusBeforeThePostedDrainStillRequiresAFreshSend() {
        queue.send(message("first"))
        queue.send(message("later"))
        queue.completed()
        focused = false
        queue.focusLost()
        focused = true
        posted.removeAt(0)()
        assertTrue(queue.paused)
        assertEquals(listOf("first"), sent)
        assertTrue(queue.retry(0))
    }

    @Test fun reviewingContextPausesActiveOrPostedTurnsWithoutResumingOnCancel() {
        for (state in listOf("active", "stopped", "saving", "scheduled")) {
            queue.reset()
            sent.clear()
            queue.send(message("first"))
            queue.send(message("second"))
            when (state) {
                "stopped" -> queue.failed()
                "saving" -> queue.answered()
                "scheduled" -> queue.completed()
            }
            queue.pauseForReview()
            queue.completed()
            posted.toList().forEach { it() }
            posted.clear()
            assertFalse(queue.busy)
            assertTrue(queue.paused)
            assertEquals(listOf("first"), sent)
            val expected = if (state in setOf("active", "stopped")) listOf("first", "second") else listOf("second")
            assertEquals(expected, entries.map { it.text })
            assertTrue(queue.retry(0))
            assertEquals(listOf("first", expected.first()), sent)
        }
    }

    @Test fun onlyConfirmedChangesDiscardPausedPromptsAndRevocationStillPreventsRecovery() {
        queue.send(message("first"))
        queue.send(message("second"))
        queue.failed()
        queue.pauseForReview()
        assertEquals(2, entries.size)
        queue.clear()
        assertFalse(queue.retry(0))
        queue.send(message("next"))
        queue.pauseForReview()
        ready = false
        assertNull(queue.remove(0))
        assertTrue(entries.isEmpty())
    }

    @Test fun localSendAndInterruptValidateTheDraftBeforeChangingTheQueue() {
        val limit = LocalTextRequest.MAX_DRAFT_CHARS
        for (text in listOf("first", "second", "third")) assertTrue(queue.send(message(text), localMode = true))
        for (interrupt in listOf(false, true)) {
            assertFalse(queue.send(message("x".repeat(limit + 1)), interrupt, localMode = true))
            assertFalse(queue.send(message("x\u0000y"), interrupt, localMode = true))
            assertFalse(queue.send(AiChatQueue.Message(AiAction.TRANSLATE, "x", "en"), interrupt, localMode = true))
            assertEquals(listOf("second", "third"), entries.map { it.text })
            assertEquals(listOf("first"), sent)
            assertTrue(queue.busy)
            assertEquals(0, cancellations)
        }
        assertTrue(queue.send(message("x".repeat(limit)), interrupt = true, localMode = true))
        assertEquals(1, cancellations)
        assertTrue(entries.isEmpty())
        assertEquals(limit, sent.last().length)
        assertTrue(queue.send(message("x".repeat(limit + 1)), interrupt = true, localMode = false))
    }

    @Test fun completedDrainsInOrderOnceAndAllowsEditingBeforeDispatch() {
        queue.send(message("first")); queue.send(message("second")); queue.send(message("third"))
        queue.completed(); queue.completed()
        assertEquals(1, posted.size)
        assertEquals("second", queue.remove(0)?.text)
        posted.removeAt(0)()
        assertEquals(listOf("first", "third"), sent)
    }

    @Test fun limitsBoundBothMessageCountAndCombinedCharacters() {
        queue.send(message("active"))
        repeat(4) { assertTrue(queue.send(message("next"))) }
        assertFalse(queue.send(message("fifth")))
        queue.reset(); queue.send(message("active"))
        assertTrue(queue.send(message("x".repeat(AiLimits.MAX_INPUT_CHARS))))
        assertFalse(queue.send(message("overflow")))
        assertEquals(1, entries.size)
    }

    @Test fun resetAndFailureInvalidateAlreadyPostedDrain() {
        for (reset in listOf(true, false)) {
            queue.send(message("first")); queue.send(message("stale")); queue.completed()
            if (reset) queue.reset() else queue.failed()
            posted.removeAt(0)()
            assertFalse(queue.busy)
            assertEquals(if (reset) emptyList() else listOf("stale"), entries.map { it.text })
        }
        assertFalse("stale" in sent)
    }

    @Test fun contextEditDropsTheOldQueueWithoutCancellingTheSaveOrReplayingPrompts() {
        queue.send(message("answered"))
        queue.send(message("stale"))
        queue.answered()
        queue.clear()
        queue.completed()
        assertEquals(0, cancellations)
        assertTrue(posted.isEmpty())
        assertFalse(queue.busy)
        assertTrue(entries.isEmpty())
        assertTrue(queue.send(message("edited")))
        assertEquals(listOf("answered", "edited"), sent)
    }

    @Test fun failedTurnAndQueueCanBeRecoveredIndividuallyWithoutAutomaticReplay() {
        queue.send(message("active")); queue.send(message("later"))
        queue.failed()
        assertEquals(listOf("active", "later"), entries.map { it.text })
        assertTrue(queue.retry(0))
        queue.completed()
        assertTrue(posted.isEmpty())
        assertEquals(listOf("active", "active"), sent)
        ready = false
        assertNull(queue.remove(0))
        assertTrue(entries.isEmpty())
    }

    @Test fun cancellationAtCapacityRetainsEveryQuestionWithinTheOriginalBounds() {
        queue.send(message("x".repeat(AiLimits.MAX_INPUT_CHARS)))
        repeat(4) { queue.send(message("queued $it")) }
        queue.failed()
        assertEquals(5, entries.size)
        assertFalse(queue.send(message("extra")))
        queue.reset()
        assertTrue(entries.isEmpty())
        assertFalse(queue.retry(0))
    }

    @Test fun storageFailureRecoversOnlyUnsentMessages() {
        queue.send(message("answered")); queue.send(message("later"))
        queue.failed(recoverActive = false)
        assertEquals(listOf("later"), entries.map { it.text })
    }

    @Test fun changedPermissionAtDrainDiscardsRemainingMessages() {
        queue.send(message("first")); queue.send(message("stale")); queue.completed()
        ready = false
        posted.removeAt(0)()
        assertEquals(listOf("first"), sent)
        assertTrue(entries.isEmpty())
    }

    @Test fun interruptRevokesOldDrainAndCancelsBeforeReplacement() {
        queue.send(message("first")); queue.send(message("stale")); queue.completed()
        assertTrue(queue.send(message("replacement"), interrupt = true))
        posted.removeAt(0)()
        assertEquals(listOf("first", "replacement"), sent)
        assertEquals(1, cancellations)
        assertTrue(queue.busy)
    }

    @Test fun rejectedDispatcherStopsWithoutSubmittingOrKeepingDrafts() {
        val local = AiChatQueue({ true }, { false }, { sent += it.text }, {}) { values, _ -> entries = values }
        local.send(message("first")); local.send(message("second")); local.completed()
        assertEquals(listOf("first"), sent)
        assertTrue(entries.isEmpty())
        assertFalse(local.busy)
    }

    @Test fun invalidReplacementDoesNotCancelAnExistingTask() {
        queue.send(message("first"))
        assertFalse(queue.send(message(" "), interrupt = true))
        assertTrue(queue.busy)
        assertEquals(0, cancellations)
    }
}
