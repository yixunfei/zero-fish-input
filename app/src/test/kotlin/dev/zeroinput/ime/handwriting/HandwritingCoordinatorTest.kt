package dev.zeroinput.ime.handwriting

import android.app.Application
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class HandwritingCoordinatorTest {
    @Test fun fatalWorkerErrorQueuesRetryBeforeItEscapesTheWorker() {
        val callbackPosted = CountDownLatch(1)
        val handler = Handler(Looper.getMainLooper())
        val results = mutableListOf<HandwritingResult>()
        val coordinator = HandwritingCoordinator(handler, {
            throw AssertionError("Public recognizer fixture")
        }, results::add, postMain = { runnable ->
            val accepted = handler.post(runnable)
            if (accepted) callbackPosted.countDown()
            accepted
        })

        try {
            coordinator.request(listOf(floatArrayOf(0f, 0f)))
            ShadowLooper.idleMainLooper(DEBOUNCE_DELAY_MS)
            assertTrue(callbackPosted.await(5, TimeUnit.SECONDS))
            ShadowLooper.idleMainLooper()
            assertEquals(listOf(HandwritingResult.Retry), results)
        } finally {
            coordinator.close()
            ShadowLooper.idleMainLooper()
        }
    }

    private companion object {
        const val DEBOUNCE_DELAY_MS = 200L
    }
}
