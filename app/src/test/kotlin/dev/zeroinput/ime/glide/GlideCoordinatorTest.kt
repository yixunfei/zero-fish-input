package dev.zeroinput.ime.glide

import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.ui.GlideLetterCase
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class GlideCoordinatorTest {
    @Test fun closingReleasesDecoderOnItsWorkerExactlyOnce() {
        val released = CountDownLatch(1)
        var decodeThread: Thread? = null
        var closeThread: Thread? = null
        val closes = java.util.concurrent.atomic.AtomicInteger()
        val decoder = object : GlideDecoder {
            override fun decode(request: GlideRequest, isCancelled: () -> Boolean): List<GlideCandidate> {
                decodeThread = Thread.currentThread()
                return listOf(candidate)
            }
            override fun close() {
                closeThread = Thread.currentThread()
                closes.incrementAndGet()
                released.countDown()
            }
        }
        val test = Harness(decoder)
        test.coordinator.request(request(), GlideLetterCase.LOWER)
        test.complete()
        test.close()
        test.close()
        assertTrue(released.await(5, TimeUnit.SECONDS))
        assertSame(decodeThread, closeThread)
        assertEquals(1, closes.get())
        assertTrue(test.callbacks.isEmpty())
    }

    private val candidate = GlideCandidate("hello", "hello", 0.9f)
    private fun request(layout: GlideLayout = GlideLayout.ENGLISH_QWERTY) = GlideRequest(layout,
        listOf(GlidePoint(0.1f, 0.1f, 0), GlidePoint(0.9f, 0.1f, 100)),
        listOf(GlideKey('h', 0f, 0f, 0.2f, 0.3f), GlideKey('o', 0.8f, 0f, 1f, 0.3f)))

    private class Harness(val decoder: GlideDecoder) : AutoCloseable {
        var identity: GlideSessionIdentity? = GlideSessionIdentity(1, 1, GlideLayout.ENGLISH_QWERTY)
        val callbacks = ConcurrentLinkedQueue<Runnable>()
        var posted = CountDownLatch(1)
        var results = emptyList<GlideCandidate>()
        var failed = false
        val coordinator = GlideCoordinator({ decoder }, { identity },
            { callbacks.add(it); posted.countDown(); true }, { callbacks.remove(it); Unit },
            { values, failure -> results = values; failed = failure })
        fun complete() { assertTrue(posted.await(5, TimeUnit.SECONDS)); callbacks.poll()?.run() }
        override fun close() = coordinator.close()
    }

    @Test fun deliveryCanOnlyPublishOnce() {
        Harness(GlideDecoder { _, _ -> listOf(candidate) }).use { test ->
            test.coordinator.request(request(), GlideLetterCase.LOWER)
            assertTrue(test.posted.await(5, TimeUnit.SECONDS))
            val delivery = test.callbacks.remove()
            delivery.run()
            assertEquals(listOf(candidate), test.results)
            test.results = emptyList()
            delivery.run()
            assertTrue(test.results.isEmpty())
        }
    }

    @Test fun lateDeliveryCannotDetachNextQueuedResult() {
        Harness(GlideDecoder { _, _ -> listOf(candidate) }).use { test ->
            test.coordinator.request(request(), GlideLetterCase.LOWER)
            assertTrue(test.posted.await(5, TimeUnit.SECONDS))
            val previous = test.callbacks.remove()
            test.posted = CountDownLatch(1)
            test.coordinator.request(request(), GlideLetterCase.LOWER)
            assertTrue(test.posted.await(5, TimeUnit.SECONDS))
            previous.run()
            test.coordinator.invalidate()
            assertTrue(test.callbacks.isEmpty())
            assertTrue(test.results.isEmpty())
        }
    }

    @Test fun englishChoicesShowTheExactSpellingAvailableForOneReplay() {
        val contraction = GlideCandidate("can't", "can't", 0.8f)
        val spellings = mapOf(
            GlideLetterCase.LOWER to listOf("hello", "can't"),
            GlideLetterCase.INITIAL_CAPITAL to listOf("Hello", "Can't"),
            GlideLetterCase.UPPER to listOf("HELLO", "CAN'T"),
        )
        for ((case, expected) in spellings) {
            Harness(GlideDecoder { _, _ -> listOf(candidate, contraction) }).use { test ->
                test.coordinator.request(request(), case)
                test.complete()
                assertEquals(expected, test.results.map { it.displayText })
                assertEquals(listOf(candidate.score, contraction.score), test.results.map { it.score })
                if (case != GlideLetterCase.LOWER) assertNull(test.coordinator.consume(contraction))
                val choice = test.results.last()
                assertEquals(choice.displayText, test.coordinator.consume(choice))
                assertNull(test.coordinator.consume(choice))
            }
        }
    }

    @Test fun pinyinKeepsItsReadingHintAndReplaysOnlyTheCode() {
        val pinyin = GlideCandidate("nihao", "ni hao", 0.9f)
        Harness(GlideDecoder { _, _ -> listOf(pinyin) }).use { test ->
            val layout = GlideLayout.PINYIN_QWERTY
            test.identity = GlideSessionIdentity(1, 1, layout)
            test.coordinator.request(request(layout), GlideLetterCase.UPPER)
            test.complete()
            assertEquals(listOf(pinyin), test.results)
            assertEquals(pinyin.inputCode, test.coordinator.consume(pinyin))
        }
    }

    @Test fun interactionCanAdvanceOnlyOnceOnTheOriginalEditorAndLayout() {
        Harness(GlideDecoder { _, _ -> listOf(candidate) }).use { test ->
            val original = requireNotNull(test.identity)
            val expected = original.copy(interaction = original.interaction + 1)
            fun register(next: GlideSessionIdentity?): GlideSessionIdentity? {
                test.identity = original
                return test.coordinator.beginInteraction {
                    test.coordinator.invalidate()
                    test.identity = next
                }
            }
            assertNull(register(null))
            assertNull(register(original))
            assertNull(register(expected.copy(session = 2)))
            assertNull(register(expected.copy(layout = GlideLayout.PINYIN_QWERTY)))
            assertNull(register(expected.copy(interaction = expected.interaction + 1)))
            assertEquals(expected, register(expected))
        }
    }

    @Test fun newEditorRejectsAlreadyPostedResult() {
        Harness(GlideDecoder { _, _ -> listOf(candidate) }).use { test ->
            test.coordinator.request(request(), GlideLetterCase.LOWER)
            assertTrue(test.posted.await(5, TimeUnit.SECONDS))
            test.identity = GlideSessionIdentity(2, 1, GlideLayout.ENGLISH_QWERTY)
            test.callbacks.poll()?.run()
            assertTrue(test.results.isEmpty())
            assertNull(test.coordinator.consume(candidate))
        }
    }

    @Test fun privacyRevocationOrNewInteractionRejectsVisibleChoice() {
        for (next in listOf(null, GlideSessionIdentity(1, 2, GlideLayout.ENGLISH_QWERTY))) {
            Harness(GlideDecoder { _, _ -> listOf(candidate) }).use { test ->
                test.coordinator.request(request(), GlideLetterCase.LOWER)
                test.complete()
                test.identity = next
                assertNull(test.coordinator.consume(candidate))
            }
        }
    }

    @Test fun cancellingRemovesQueuedDeliveryAndCannotResurrectChoices() {
        Harness(GlideDecoder { _, _ -> listOf(candidate) }).use { test ->
            test.coordinator.request(request(), GlideLetterCase.LOWER)
            assertTrue(test.posted.await(5, TimeUnit.SECONDS))
            test.coordinator.invalidate()
            assertTrue(test.callbacks.isEmpty())
            assertNull(test.coordinator.consume(candidate))
        }
    }

    @Test fun decoderFailureHasNoInsertableCandidate() {
        Harness(GlideDecoder { _, _ -> throw IllegalStateException("Public fixture failure") }).use { test ->
            test.coordinator.request(request(), GlideLetterCase.LOWER)
            test.complete()
            assertTrue(test.failed)
            assertTrue(test.results.isEmpty())
            assertNull(test.coordinator.consume(candidate))
        }
    }

    @Test fun backgroundRevocationImmediatelyRejectsChoiceBeforeMainCleanup() {
        Harness(GlideDecoder { _, _ -> listOf(candidate) }).use { test ->
            test.coordinator.request(request(), GlideLetterCase.LOWER)
            test.complete()
            val revoked = CountDownLatch(1)
            Thread { test.coordinator.revoke(); revoked.countDown() }.start()
            assertTrue(revoked.await(2, TimeUnit.SECONDS))
            assertNull(test.coordinator.consume(candidate))
        }
    }

    @Test fun differentActiveLayoutCannotStartDecode() {
        var called = false
        Harness(GlideDecoder { _, _ -> called = true; listOf(candidate) }).use { test ->
            test.identity = GlideSessionIdentity(1, 1, GlideLayout.PINYIN_NINE_KEY)
            test.coordinator.request(request(), GlideLetterCase.LOWER)
            assertFalse(called)
            assertTrue(test.callbacks.isEmpty())
        }
    }

    @Test fun rejectedWorkerLeavesKeyboardUsableAndReportsFailure() {
        val executor = Executors.newSingleThreadExecutor().apply { shutdown() }
        var failed = false
        val coordinator = GlideCoordinator({ GlideDecoder { _, _ -> listOf(candidate) } },
            { GlideSessionIdentity(1, 1, GlideLayout.ENGLISH_QWERTY) }, { it.run(); true }, {},
            { values, failure -> assertTrue(values.isEmpty()); failed = failure }, executor)
        coordinator.use { it.request(request(), GlideLetterCase.LOWER); assertTrue(failed) }
    }
}
