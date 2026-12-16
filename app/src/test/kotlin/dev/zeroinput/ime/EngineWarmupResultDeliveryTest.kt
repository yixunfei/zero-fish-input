package dev.zeroinput.ime

import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.core.PreparedInputEngine
import dev.zeroinput.ime.core.privacy.*
import org.junit.Assert.*
import org.junit.Test

class EngineWarmupResultDeliveryTest {
    @Test fun aWorkerFinishingAfterCancellationCannotQueueOrDisplaceTheNextResult() {
        val queued = mutableListOf<Runnable>()
        val delivered = mutableListOf<Long>()
        val first = TrackingEngine()
        val second = TrackingEngine()
        EngineWarmupResultDelivery({ queued.add(it) }, removePosted = { queued.remove(it) }) { result ->
            delivered.add(result.ticket)
        }.use { delivery ->
            delivery.discardThrough(1)
            delivery.offer(prepared(first))
            assertEquals(1, first.closes)
            assertTrue(queued.isEmpty())
            delivery.offer(prepared(second).copy(ticket = 2))
            delivery.discardThrough(1)
            assertTrue(delivery.holds(2))
            queued.single().run()
            assertEquals(listOf(2L), delivered)
            assertEquals(1, second.closes)
        }
    }

    @Test fun cancellationAndDuplicateOfferCannotCloseAnEngineWhileItIsBeingDelivered() {
        val queued = mutableListOf<Runnable>()
        val engine = TrackingEngine()
        lateinit var delivery: EngineWarmupResultDelivery
        delivery = EngineWarmupResultDelivery({ queued.add(it) }) { result ->
            delivery.discardThrough(result.ticket)
            delivery.offer(result)
            assertTrue(delivery.holds(result.ticket))
            assertEquals(0, engine.closes)
        }
        delivery.use {
            it.offer(prepared(engine))
            queued.removeAt(0).run()
            assertFalse(it.holds(1))
            assertTrue(queued.isEmpty())
            assertEquals(1, engine.closes)
        }
    }

    @Test fun lateCallbackFromARejectedPostCannotConsumeTheRetry() {
        val queued = mutableListOf<Runnable>()
        var delivered = 0
        val delivery = EngineWarmupResultDelivery({ queued += it; queued.size > 1 }) { delivered++ }
        val first = TrackingEngine()
        val second = TrackingEngine()
        delivery.use {
            it.offer(prepared(first))
            assertEquals(1, first.closes)
            it.offer(prepared(second).copy(ticket = 2))
            queued.first().run()
            assertEquals(0, delivered)
            assertEquals(0, second.closes)
            queued.last().run()
            assertEquals(1, delivered)
            assertEquals(1, second.closes)
        }
    }

    @Test fun lateOldTicketCannotReplaceTheCurrentUnavailableResult() {
        val queued = mutableListOf<Runnable>()
        val results = mutableListOf<EngineWarmupResult>()
        val delivery = EngineWarmupResultDelivery({ queued += it; true }) { results += it }
        val engine = TrackingEngine()
        val old = prepared(engine)
        val current = EngineWarmupResult.Unavailable(old.ticket + 1, old.request)

        delivery.offer(current)
        delivery.offer(old)
        queued.removeAt(0).run()

        assertEquals(listOf(current), results)
        assertEquals(1, engine.closes)
        assertTrue(queued.isEmpty())
        delivery.close()
    }

    @Test fun cancellationDuringPostOrReadinessReleasesPreparedOwnershipAndPropagates() {
        for (duringPost in listOf(true, false)) {
            val engine = TrackingEngine()
            val queued = mutableListOf<Runnable>()
            val delivery = EngineWarmupResultDelivery({
                if (duringPost) throw java.util.concurrent.CancellationException()
                queued += it; true
            }, { throw java.util.concurrent.CancellationException() }) { error("Cancelled delivery") }
            try {
                assertThrows(java.util.concurrent.CancellationException::class.java) {
                    delivery.offer(prepared(engine))
                    queued.single().run()
                }
                assertEquals(1, engine.closes)
            } finally { delivery.close() }
        }
    }

    @Test fun activeCompositionReleasesPreparedEngineUntilNextWarmup() {
        val queued = mutableListOf<Runnable>()
        var ready = false
        var delivered = 0
        val delivery = EngineWarmupResultDelivery({ queued += it; true }, { ready },
            removePosted = { queued.remove(it) }) { delivered++ }
        val first = TrackingEngine()
        delivery.offer(prepared(first))
        queued.removeAt(0).run()
        assertEquals(1, first.closes)
        assertEquals(0, delivered)
        ready = true
        delivery.resume()
        assertTrue(queued.isEmpty())
        assertEquals(0, delivered)
        delivery.close()
        assertEquals(1, first.closes)
    }

    @Test fun closingOrRejectedPostReleasesDeferredNativeOwnership() {
        val queued = mutableListOf<Runnable>()
        val engine = TrackingEngine()
        val delivery = EngineWarmupResultDelivery({ queued += it; true }, { false },
            removePosted = { queued.remove(it) }) { error("Stale delivery") }
        delivery.offer(prepared(engine))
        queued.removeAt(0).run()
        delivery.close()
        delivery.resume()
        assertEquals(1, engine.closes)
        assertTrue(queued.isEmpty())
        val rejected = TrackingEngine()
        EngineWarmupResultDelivery({ false }) { error("Rejected") }.offer(prepared(rejected))
        assertEquals(1, rejected.closes)
    }

    @Test fun closeRemovesQueuedDeliveryAndReleasesItsPreparedEngine() {
        val queued = mutableListOf<Runnable>()
        val engine = TrackingEngine()
        val delivery = EngineWarmupResultDelivery({ queued += it; true },
            removePosted = { queued.remove(it) }) { error("Closed delivery") }

        delivery.offer(prepared(engine))
        delivery.close()

        assertTrue(queued.isEmpty())
        assertEquals(1, engine.closes)
    }

    private fun prepared(engine: InputEngine): EngineWarmupResult.Prepared {
        val privacy = SessionPrivacy(false, true, false, PrivacyReason.USER_DISABLED)
        val request = EngineWarmupRequest(1, InputLanguage.CHINESE, null, null, privacy)
        return EngineWarmupResult.Prepared(1, request, PreparedInputEngine(InputLanguage.CHINESE, null, null,
            privacy, EngineSnapshot.Empty, engine))
    }

    private class TrackingEngine : InputEngine {
        var closes = 0
        override val descriptor = EngineDescriptor("fixture", "Fixture", "1", setOf(InputLanguage.CHINESE))
        override val snapshot = EngineSnapshot.Empty
        override fun start(context: EditorContext) = snapshot
        override fun handle(key: EngineKey) = EngineUpdate(snapshot, consumed = false)
        override fun selectCandidate(index: Int) = EngineUpdate(snapshot, consumed = false)
        override fun changePage(direction: PageDirection) = EngineUpdate(snapshot, consumed = false)
        override fun reset() = snapshot
        override fun close() { closes++ }
    }
}
