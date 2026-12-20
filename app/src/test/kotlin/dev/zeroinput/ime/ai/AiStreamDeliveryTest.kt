package dev.zeroinput.ime.ai

import dev.zeroinput.ai.api.AiStreamEvent
import org.junit.Assert.*
import org.junit.Test

class AiStreamDeliveryTest {
    @Test fun localProgressIsNonterminalAndCannotReplaceATimeoutOrSurviveClosure() {
        val tasks = mutableListOf<() -> Unit>()
        val events = mutableListOf<AiStreamEvent>()
        val delivery = AiStreamDelivery({ tasks.add(it); true }, events::add)
        delivery.offer(AiStreamEvent.LocalGenerating)
        tasks.removeAt(0)()
        assertEquals(listOf(AiStreamEvent.LocalGenerating), events)
        val timeout = AiStreamEvent.Failed(dev.zeroinput.ai.api.AiProviderError.LocalTimeout())
        delivery.offer(timeout)
        delivery.offer(AiStreamEvent.LocalGenerating)
        tasks.removeAt(0)()
        assertEquals(listOf(AiStreamEvent.LocalGenerating, timeout), events)
        events.clear()
        val stale = AiStreamDelivery({ tasks.add(it); true }, events::add)
        stale.offer(AiStreamEvent.LocalGenerating)
        stale.offer(timeout)
        stale.close()
        tasks.single()()
        assertTrue(events.isEmpty())
    }

    @Test fun tokenBurstPostsOneCallbackAndDuplicateCompletionIsDiscarded() {
        val tasks = mutableListOf<() -> Unit>()
        val events = mutableListOf<AiStreamEvent>()
        val delivery = AiStreamDelivery({ tasks.add(it); true }, events::add)
        repeat(1_000) { delivery.offer(AiStreamEvent.Delta("x")) }
        delivery.offer(AiStreamEvent.Completed("done"))
        delivery.offer(AiStreamEvent.Completed("duplicate"))
        assertEquals(1, tasks.size)
        tasks.single()()
        assertEquals(1_000, (events.first() as AiStreamEvent.Delta).text.length)
        assertEquals(AiStreamEvent.Completed("done"), events.last())
        assertEquals(2, events.size)
    }
    @Test fun drainingDoesNotResetThePerResponseTextBudget() {
        val tasks = mutableListOf<() -> Unit>()
        val events = mutableListOf<AiStreamEvent>()
        val delivery = AiStreamDelivery({ tasks.add(it); true }, events::add)
        delivery.offer(AiStreamEvent.Delta("x".repeat(dev.zeroinput.ai.api.AiLimits.MAX_OUTPUT_CHARS)))
        tasks.removeAt(0)()
        delivery.offer(AiStreamEvent.Delta("x"))
        delivery.offer(AiStreamEvent.Completed("late"))
        tasks.removeAt(0)()
        assertEquals(2, events.size)
        assertTrue(events.last() is AiStreamEvent.Failed)
    }

    @Test fun closedDeliveryErasesQueuedText() {
        val tasks = mutableListOf<() -> Unit>()
        val events = mutableListOf<AiStreamEvent>()
        val delivery = AiStreamDelivery({ tasks.add(it); true }, events::add)
        delivery.offer(AiStreamEvent.Delta("fixture"))
        delivery.close()
        tasks.single()()
        assertTrue(events.isEmpty())
    }

    @Test fun callbackFailureClosesDeliveryAndDoesNotContinueWithTerminalEvents() {
        val tasks = mutableListOf<() -> Unit>()
        val events = mutableListOf<AiStreamEvent>()
        val delivery = AiStreamDelivery({ tasks.add(it); true }, { event ->
            events.add(event)
            if (event is AiStreamEvent.Delta) throw IllegalStateException("Public callback fixture")
        })
        delivery.offer(AiStreamEvent.Delta("sample"))
        delivery.offer(AiStreamEvent.Completed("done"))

        tasks.single()()

        assertEquals(1, events.size)
        assertTrue(events.single() is AiStreamEvent.Delta)
        delivery.offer(AiStreamEvent.Completed("late"))
        assertEquals(1, events.size)
        assertEquals(1, tasks.size)
    }

    @Test fun synchronousCloseStopsTheRestOfTheDrainedBatch() {
        val tasks = mutableListOf<() -> Unit>()
        val events = mutableListOf<AiStreamEvent>()
        lateinit var delivery: AiStreamDelivery
        delivery = AiStreamDelivery({ tasks.add(it); true }, { event ->
            events.add(event)
            delivery.close()
        })
        delivery.offer(AiStreamEvent.Delta("sample"))
        delivery.offer(AiStreamEvent.Completed("done"))

        tasks.single()()

        assertEquals(1, events.size)
        assertTrue(events.single() is AiStreamEvent.Delta)
    }

    @Test fun fatalPostFailureClosesDeliveryAndPropagates() {
        val failure = AssertionError("Public posting fixture")
        val delivery = AiStreamDelivery({ throw failure }, {})

        assertSame(failure, assertThrows(AssertionError::class.java) {
            delivery.offer(AiStreamEvent.Delta("sample"))
        })
        delivery.offer(AiStreamEvent.Completed("late"))
    }
}
