package dev.zeroinput.ime.ai

import android.os.Handler
import android.os.Looper
import dev.zeroinput.ai.api.*
import dev.zeroinput.ime.ai.AiWorkbenchControllerTest.Fixture
import dev.zeroinput.ime.ai.page.AiPageReferenceBinding
import dev.zeroinput.ime.ai.page.PageReferenceBroker
import dev.zeroinput.ime.ai.page.PageTextSnapshot
import dev.zeroinput.ime.ai.page.PageTextSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AiConversationTransitionTest {
    @Test fun aFailedStreamAfterValidDeltasNeverOffersOrPersistsAPartialAnswer() {
        val f = Fixture()
        f.controller.submit(AiAction.ASK, "question", null)
        f.provider.emit(AiStreamEvent.Delta("partial"))
        f.ui.drain()
        assertTrue(f.events.last() is AiStreamEvent.Delta)
        f.provider.emit(AiStreamEvent.Failed(AiProviderError.Response("invalid response")))
        f.flush()
        assertTrue(f.events.last() is AiStreamEvent.Failed)
        assertNull(f.controller.consumeResult { fail(); false })
        assertTrue(f.controller.contextState.messages.isEmpty())
        assertEquals(0, f.store.writes)
    }

    private fun withSelectedPage(test: (Fixture, AiPageReferenceBinding, PageReferenceBroker) -> Unit) {
        lateinit var pages: AiPageReferenceBinding
        val f = Fixture(referencesCurrent = { pages.referencesCurrent() })
        val broker = PageReferenceBroker(f.worker, { f.ui.execute(it); true }, { true })
        broker.attach(PageTextSource { _, _ -> PageTextSnapshot(listOf("public page"), false) }).use {
            pages = AiPageReferenceBinding(broker, Handler(Looper.getMainLooper()), f.controller,
                { true }, { "fixture" }, { null }, { fail() }, { fail() })
            pages.use {
                pages.request()
                f.flush()
                pages.apply(listOf(0))
                assertEquals(1, f.controller.contextState.references.size)
                test(f, pages, broker)
            }
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun leavingPageReviewRevokesQueuedCaptureAndTimeoutWithoutTouchingTheNextReview() {
        val f = Fixture()
        val broker = PageReferenceBroker(f.worker, { f.ui.execute(it); true }, { true })
        val main = shadowOf(Looper.getMainLooper())
        var count = 0
        broker.attach(PageTextSource { _, _ -> PageTextSnapshot(listOf("page ${++count}"), false) }).use {
            AiPageReferenceBinding(broker, Handler(Looper.getMainLooper()), f.controller,
                { true }, { "fixture" }, { null }, { fail() }, { fail() }).use { pages ->
                pages.request()
                f.worker.drain()
                pages.invalidate()
                main.idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
                pages.request()
                f.worker.drain()
                main.idleFor(PageReferenceBroker.CAPTURE_TIMEOUT_MS - 500, java.util.concurrent.TimeUnit.MILLISECONDS)
                f.ui.drain()
                pages.apply(listOf(0))
                assertEquals(listOf("page 2"), f.controller.contextState.references.map { it.text })
            }
        }
        main.idle()
    }

    @Test fun anOldPageCannotStrandTheSaveOfAPageFreeTurn() {
        for (clear in listOf(false, true)) withSelectedPage { f, pages, broker ->
            val revision = f.controller.contextState.revision
            assertTrue(if (clear) f.controller.clearContext(revision) else f.controller.removeReference(revision, 0))
            if (clear) broker.invalidate()
            assertTrue(pages.prepareSubmission())
            f.answer()
            assertTrue(f.provider.requests.single().references.isEmpty())
            assertTrue(f.controller.savingAnswer)
            broker.invalidate()
            f.worker.drain()
            shadowOf(Looper.getMainLooper()).idle()
            f.flush()
            assertEquals(1, f.store.writes)
            assertEquals(listOf(true), f.settled)
            assertEquals(AiConversationSaveState.IDLE, f.saves.last())
            assertEquals("one", f.controller.consumeResult { true })
        }
    }

    @Test fun aTurnUsingAPageStillExpiresAfterEditingTheNextSelection() {
        for (observerFirst in listOf(false, true)) withSelectedPage { f, pages, broker ->
            assertTrue(pages.prepareSubmission())
            f.answer()
            assertEquals(1, f.provider.requests.single().references.size)
            assertTrue(f.controller.removeReference(f.controller.contextState.revision, 0))
            assertFalse(pages.prepareSubmission())
            f.controller.newConversation { fail("Revocation cannot resume a transition") }
            broker.invalidate()
            if (observerFirst) shadowOf(Looper.getMainLooper()).idle()
            f.worker.drain()
            f.ui.drain()
            assertFalse(f.controller.savingAnswer)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(AiConversationSaveState.UNSAVED, f.saves.last())
            assertEquals(0, f.store.writes)
            assertNull(f.controller.consumeResult { error("Expired page was used") })
        }
    }

    @Test fun losingThePageAfterAContextEditStillRetiresTheSavedInsertionPreview() {
        withSelectedPage { f, pages, broker ->
            assertTrue(pages.prepareSubmission())
            f.answer()
            f.flush()
            assertEquals(1, f.store.writes)
            assertTrue(f.controller.clearContext(f.controller.contextState.revision))
            broker.invalidate()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(f.controller.consumeResult { error("Stale answer inserted") })
        }
    }

    private fun Fixture.answer() {
        controller.submit(AiAction.ASK, "first", null)
        provider.emit(AiStreamEvent.Completed("one"))
        ui.drain()
    }

    @Test fun aSecondSendCannotCancelOrBypassTheAcceptedNewChat() {
        for (outcome in listOf("save", "fail", "cancel")) {
            val f = Fixture()
            f.answer()
            var starts = 0
            f.controller.newConversation { starts++ }
            f.controller.stopForEdit()
            f.controller.submit(AiAction.ASK, "too early", null)
            assertEquals(1, f.provider.requests.size)
            assertEquals(AiConversationSaveState.WAITING, f.saves.last())
            f.store.failWrite = outcome == "fail"
            if (outcome == "cancel") f.controller.cancelRequest()
            f.flush()
            if (outcome == "save") {
                assertEquals(1, starts)
                assertEquals(1, f.store.writes)
                f.controller.submit(AiAction.ASK, "second", null)
                assertNull(f.provider.requests.last().conversationId)
                assertTrue(f.provider.requests.last().history.isEmpty())
            } else {
                assertEquals(0, starts)
                assertEquals(0, f.store.writes)
                assertEquals(AiConversationSaveState.UNSAVED, f.saves.last())
            }
        }
    }

    @Test fun onlyTheLastLoadedChatCanReceiveTheFollowUp() {
        val f = Fixture()
        val first = AiConversation(title = "first")
        val last = AiConversation(title = "last", messages = listOf(AiMessage(AiRole.USER, "earlier")))
        f.repository.upsert(first)
        f.repository.upsert(last)
        f.controller.selectConversation(first.id)
        f.worker.drain()
        var loaded = 0
        f.controller.selectConversation(last.id, onLoaded = { loaded++ })
        f.controller.stopForEdit()
        f.ui.drain()
        f.controller.submit(AiAction.ASK, "too early", null)
        assertTrue(f.provider.requests.isEmpty())
        f.flush()
        assertEquals(1, loaded)
        f.controller.submit(AiAction.ASK, "follow up", null)
        assertEquals(last.id, f.provider.requests.single().conversationId)
        assertEquals(last.messages, f.provider.requests.single().history)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.flush()
        assertEquals(2, f.repository.list().size)
        assertEquals(3, f.repository.find(last.id)?.messages?.size)
    }

    @Test fun missingOrUnreadableChatNeedsAnExplicitDestinationBeforeSending() {
        for (reject in listOf(true, false)) {
            val f = Fixture()
            f.worker.reject = reject
            f.controller.selectConversation("missing")
            f.flush()
            f.controller.stopForEdit()
            f.controller.submit(AiAction.ASK, "pending", null)
            assertTrue(f.provider.requests.isEmpty())
            f.worker.reject = false
            f.controller.newConversation()
            f.controller.submit(AiAction.ASK, "confirmed", null)
            assertNull(f.provider.requests.single().conversationId)
        }
    }

    @Test fun nextContextEditsLeaveTheFinishedAnswerInsertableAndSavedExactlyOnce() {
        for (edit in listOf("clear", "uncheck", "remove")) {
            val f = Fixture()
            val controller = f.controller
            assertTrue(controller.addReferences(controller.contextState.revision, listOf(AiReference("fixture"))))
            f.answer()
            val revision = controller.contextState.revision
            assertTrue(when (edit) {
                "clear" -> controller.clearContext(revision)
                "uncheck" -> controller.includeHistory(revision, 0, false)
                else -> controller.removeReference(revision, 0)
            })
            f.flush()
            assertEquals(1, f.store.writes)
            assertEquals(2, f.repository.list().single().messages.size)
            assertEquals("one", controller.consumeResult { true })
            assertEquals(listOf(true), f.settled)
        }
    }

    @Test fun aContextEditCannotPreventRevocationOfThePendingSave() {
        val f = Fixture()
        f.answer()
        f.controller.clearContext(f.controller.contextState.revision)
        f.generation.invalidate()
        f.repository.clear()
        f.flush()
        assertEquals(0, f.store.writes)
        assertNull(f.controller.consumeResult { true })
    }

    @Test fun overlappingEditsOfDifferentRowsCommitIndependentlyAndDuplicateEditsReportConflict() {
        val f = Fixture()
        f.repository.upsert(AiConversation(title = "first"))
        f.repository.upsert(AiConversation(title = "second"))
        val (a, b) = f.repository.listSummaries()
        f.controller.renameConversation(a, "A")
        f.controller.renameConversation(b, "B")
        f.controller.renameConversation(a, "duplicate")
        f.flush()
        assertEquals("A", f.repository.find(a.id)?.title)
        assertEquals("B", f.repository.find(b.id)?.title)
        assertEquals(1, f.listConflicts)
    }

    @Test fun deletingOneRowOnlyCancelsItsOwnPendingRename() {
        val f = Fixture()
        f.repository.upsert(AiConversation(title = "first"))
        f.repository.upsert(AiConversation(title = "second"))
        val (a, b) = f.repository.listSummaries()
        f.controller.renameConversation(a, "A")
        f.controller.renameConversation(b, "B")
        f.controller.deleteConversation(a)
        f.flush()
        assertNull(f.repository.find(a.id))
        assertEquals("B", f.repository.find(b.id)?.title)
    }
}
