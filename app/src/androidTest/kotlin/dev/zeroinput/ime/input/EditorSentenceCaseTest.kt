package dev.zeroinput.ime.input

import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.text.TextUtils
import android.view.inputmethod.InputConnectionWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class EditorSentenceCaseTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val main = Handler(Looper.getMainLooper())

    @Test fun slowEditorDoesNotBlockTheNextEditorsCapitalization() {
        val hints = EditorSentenceCase()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val delivered = CountDownLatch(1)
        val results = mutableListOf<Boolean>()
        try {
            instrumentation.runOnMainSync {
                hints.query(editor {
                    entered.countDown()
                    try { release.await(10, TimeUnit.SECONDS) } catch (_: InterruptedException) { }
                    0
                }, main) { results += it }
            }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                hints.cancel()
                hints.query(editor { TextUtils.CAP_MODE_SENTENCES }, main) {
                    results += it
                    delivered.countDown()
                }
            }
            assertTrue(delivered.await(3, TimeUnit.SECONDS))
            assertEquals(listOf(true), results)
        } finally {
            release.countDown()
            instrumentation.runOnMainSync { hints.close() }
        }
    }

    @Test fun cancellingAnAlreadyPostedHintRemovesTheEditorCallback() {
        val hints = EditorSentenceCase()
        val posted = CountDownLatch(1)
        val delayed = object : Handler(Looper.getMainLooper()) {
            override fun sendMessageAtTime(msg: Message, uptimeMillis: Long): Boolean =
                super.sendMessageAtTime(msg, SystemClock.uptimeMillis() + 30_000).also { posted.countDown() }
        }
        try {
            instrumentation.runOnMainSync { hints.query(editor { 0 }, delayed) { fail("Cancelled hint delivered") } }
            assertTrue(posted.await(3, TimeUnit.SECONDS))
            assertTrue(delayed.hasMessages(0))
            instrumentation.runOnMainSync { hints.cancel() }
            assertFalse(delayed.hasMessages(0))
        } finally {
            instrumentation.runOnMainSync { hints.close() }
            delayed.removeCallbacksAndMessages(null)
        }
    }

    @Test fun closedOwnerCannotReadAnotherEditorOrSendAFallback() {
        val hints = EditorSentenceCase()
        var calls = 0
        instrumentation.runOnMainSync {
            hints.close()
            hints.query(editor { calls++; 0 }, main) { calls++ }
        }
        assertEquals(0, calls)
    }

    private fun editor(read: () -> Int) = object : InputConnectionWrapper(null, false) {
        override fun getCursorCapsMode(reqModes: Int): Int {
            check(Looper.myLooper() !== Looper.getMainLooper())
            check(reqModes == TextUtils.CAP_MODE_SENTENCES)
            return read()
        }
    }
}
