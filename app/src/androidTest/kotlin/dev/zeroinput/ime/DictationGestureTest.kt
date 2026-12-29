package dev.zeroinput.ime

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.ZeroInputView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

/** Exercise Android's split touch dispatch without a microphone or model. */
@RunWith(AndroidJUnit4::class)
class DictationGestureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun finalFiveSecondsGiveOneStableWarningWithoutMovingSpace() = withKeyboard {
        hold()
        for (second in listOf(24, 25, 29)) {
            main { panel.renderDictationProgress(second) }
            instrumentation.waitForIdleSync()
            main {
                val expected = if (second == 24) panel.context.getString(UiR.string.dictation_elapsed_description, 24)
                    else panel.context.getString(UiR.string.dictation_release_now)
                val label = panel.descendants.filterIsInstance<android.widget.TextView>().single {
                    it.isShown && it.text == expected
                }
                val region = if (second == 24) android.view.View.ACCESSIBILITY_LIVE_REGION_NONE
                    else android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
                assertEquals(region, label.accessibilityLiveRegion)
                assertTrue(label.layout.getLineEnd(label.lineCount - 1) == expected.length)
                assertTrue(label.layout.height <= label.height)
                val bounds = Rect().also { key.getDrawingRect(it); panel.offsetDescendantRectToMyCoords(key, it) }
                assertEquals(space, bounds)
            }
        }
        main {
            up()
            assertEquals(listOf(true), endings)
        }
    }

    @Test fun touchingTheRecordingHeaderCancelsSpaceBeforeEitherFingerLifts() = withKeyboard {
        hold()
        main {
            bothFingers(MotionEvent.ACTION_POINTER_DOWN)
            assertEquals(listOf(false), endings)
            bothFingers(MotionEvent.ACTION_POINTER_UP)
            up()
            assertEquals(listOf(false), endings)
            assertTrue(keys.isEmpty())
        }
    }

    @Test fun spaceAsTheSecondPointerCannotArmALongPress() = withKeyboard {
        main {
            panel.renderDictationProgress(0)
        }
        instrumentation.waitForIdleSync()
        main {
            down(onHeader = true)
            bothFingers(MotionEvent.ACTION_POINTER_DOWN, spaceFirst = false)
        }
        waitForHold()
        main {
            assertEquals(0, starts)
            cancel()
            assertTrue(endings.isEmpty())
            assertTrue(keys.isEmpty())
        }
    }

    @Test fun leavingAndReturningWithinOneMotionBatchCancelsTheRecording() = withKeyboard {
        hold()
        main {
            moveBackFrom(space.left - 2f)
            up()
            assertEquals(listOf(false), endings)
            assertTrue(keys.isEmpty())
        }
    }

    @Test fun excursionBeforeTimeoutCannotStartRecordingOrTypeASpace() = withKeyboard {
        main {
            down()
            moveBackFrom(space.right + 2f)
        }
        waitForHold()
        main {
            up()
            assertEquals(0, starts)
            assertTrue(endings.isEmpty())
            assertTrue(keys.isEmpty())
        }
    }

    @Test fun oversizedMotionBatchCancelsWithoutSubmitting() = withKeyboard {
        hold()
        main {
            moveBackFrom(space.left + 1f, samples = 33)
            up()
            assertEquals(listOf(false), endings)
            assertTrue(keys.isEmpty())
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledReleaseDiscardsRecordingAndAllowsANewHold() = withKeyboard {
        hold()
        main {
            up(MotionEvent.FLAG_CANCELED)
            assertEquals(listOf(false), endings)
            assertTrue(keys.isEmpty())
        }
        hold()
        main { up(); assertEquals(listOf(false, true), endings) }
    }

    @Test fun focusLossCancelsOnceAndFreshTapsAndHoldsStillWork() = withKeyboard {
        hold()
        main {
            key.onWindowFocusChanged(false)
            up()
            key.onWindowFocusChanged(true)
            assertEquals(listOf(false), endings)
            down()
            up()
            assertEquals(listOf(KeyboardAction.Space), keys)
        }
        hold()
        main {
            moveBackFrom(space.left + 1f)
            up()
            assertEquals(listOf(false, true), endings)
            assertEquals(2, starts)
            assertEquals(listOf(KeyboardAction.Space), keys)
        }
    }

    @Test fun focusLossAfterReleaseCancelsLoadingAndAllowsANewHold() = withKeyboard {
        releaseForRecognition(loading = true)
        main {
            panel.dispatchWindowFocusChanged(false)
            panel.dispatchWindowFocusChanged(true)
            panel.cancelPendingInputEvents()
            assertEquals(listOf(true, false), endings)
        }
        hold()
        main { up(); assertEquals(listOf(true, false, true), endings) }
    }

    @Test fun systemCancellationAfterReleaseStopsTranscriptionOnce() = withKeyboard {
        releaseForRecognition(loading = false)
        main {
            panel.cancelPendingInputEvents()
            panel.cancelPendingInputEvents()
            assertEquals(listOf(true, false), endings)
            assertTrue(keys.isEmpty())
        }
    }

    @Test fun replacingTheKeyboardDuringTranscriptionRevokesTheOldRequest() = withKeyboard {
        releaseForRecognition(loading = false)
        main {
            panel.release()
            assertEquals(listOf(true, false), endings)
        }
    }

    @Test fun detachingTheKeyboardDiscardsAReleasedHold() = withKeyboard {
        releaseForRecognition(loading = true)
        main {
            (panel.parent as android.view.ViewGroup).removeView(panel)
            assertEquals(listOf(true, false), endings)
        }
    }

    @Test fun oldCancelTapCannotStopANewRequestInTheSameHeader() = withKeyboard {
        releaseForRecognition(loading = true)
        instrumentation.waitForIdleSync()
        val stop = main {
            panel.descendants.filterIsInstance<android.widget.Button>().single {
                it.isShown && it.text == panel.context.getString(android.R.string.cancel)
            }
        }
        main {
            val time = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(time, time, action, stop.width / 2f, stop.height / 2f, 0)
                try { assertTrue(stop.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            panel.renderDictationProgress(null)
            panel.renderDictationProgress(null, transcribing = true)
        }
        instrumentation.waitForIdleSync()
        main {
            assertEquals(listOf(true), endings)
            assertTrue(stop.performClick())
            assertEquals(listOf(true, false), endings)
        }
    }

    @Test fun cancelledPendingHoldCannotStartOrSubmitAfterTheTimeout() = withKeyboard {
        main { down(); panel.cancelPendingInputEvents() }
        waitForHold()
        main {
            up()
            assertEquals(0, starts)
            assertTrue(endings.isEmpty() && keys.isEmpty())
        }
    }

    @Test fun disablingDictationDuringLoadingCannotReviveTheRequestWhenEnabledAgain() = withKeyboard {
        releaseForRecognition(loading = true)
        main {
            panel.renderDictationAvailability(false)
            panel.renderDictationAvailability(true)
            panel.dispatchWindowFocusChanged(false)
            panel.dispatchWindowFocusChanged(true)
            assertEquals(listOf(true, false), endings)
            down()
            up()
            assertEquals(listOf(KeyboardAction.Space), keys)
        }
    }

    private inner class Gesture(val panel: ZeroInputView) {
        val key = panel.descendants.single { it.isShown && it.contentDescription == panel.context.getString(UiR.string.dictation_hold) }
        val space = Rect().also { key.getDrawingRect(it); panel.offsetDescendantRectToMyCoords(key, it) }
        val keys = mutableListOf<KeyboardAction>()
        val endings = mutableListOf<Boolean>()
        var starts = 0
        private var downAt = 0L
        private val x = space.exactCenterX()
        private val y = space.exactCenterY()
        private val headerY = key.height / 3f

        init {
            panel.onKeyboardAction = { keys += it }
            panel.onDictationPress = { starts++; panel.renderDictationProgress(0) }
            panel.onDictationRelease = { endings += it; panel.renderDictationProgress(null) }
        }

        fun down(onHeader: Boolean = false) {
            downAt = SystemClock.uptimeMillis()
            send(MotionEvent.obtain(downAt, downAt, MotionEvent.ACTION_DOWN, x, if (onHeader) headerY else y, 0))
            assertEquals(!onHeader, key.isPressed)
        }

        fun up(flags: Int = 0) {
            val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coordinates = MotionEvent.PointerCoords().apply { x = this@Gesture.x; y = this@Gesture.y }
            send(MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, 1,
                arrayOf(pointer), arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, flags))
        }

        fun cancel() = send(MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, x, y, 0))

        fun hold() {
            val before = main { down(); starts }
            waitForHold()
            main { assertEquals(before + 1, starts) }
        }

        fun releaseForRecognition(loading: Boolean) {
            hold()
            main {
                panel.onDictationRelease = { released ->
                    endings += released
                    panel.renderDictationProgress(null, transcribing = released && !loading, loading = released && loading)
                }
                up()
                assertEquals(listOf(true), endings)
            }
        }

        fun waitForHold() {
            val elapsed = CountDownLatch(1)
            panel.postDelayed({ elapsed.countDown() }, ViewConfiguration.getLongPressTimeout().toLong() + 50)
            assertTrue(elapsed.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
        }

        fun moveBackFrom(previousX: Float, samples: Int = 1) {
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(downAt, now, MotionEvent.ACTION_MOVE, previousX, y, 0)
            repeat(samples) { event.addBatch(now + it + 1, x, y, 1f, 1f, 0) }
            send(event)
        }

        fun bothFingers(action: Int, spaceFirst: Boolean = true) {
            val props = Array(2) { index -> MotionEvent.PointerProperties().apply {
                id = index
                toolType = MotionEvent.TOOL_TYPE_FINGER
            } }
            val coords = Array(2) { index -> MotionEvent.PointerCoords().apply {
                this.x = this@Gesture.x
                this.y = if ((index == 0) == spaceFirst) this@Gesture.y else headerY
                pressure = 1f
                size = 1f
            } }
            send(MotionEvent.obtain(downAt, SystemClock.uptimeMillis(),
                action or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, props, coords, 0, 0,
                1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0))
            if (action == MotionEvent.ACTION_POINTER_DOWN && !spaceFirst) assertTrue(key.isPressed)
        }

        private fun send(event: MotionEvent) {
            try { panel.dispatchTouchEvent(event) } finally { event.recycle() }
        }
    }

    private fun withKeyboard(test: Gesture.() -> Unit) {
        val fixture = instrumentation.startActivitySync(Intent(instrumentation.targetContext,
            KeyboardPreviewFixtureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
        try {
            main { fixture.keyboard.renderDictationAvailability(true) }
            val drawn = CountDownLatch(1)
            fixture.keyboard.postOnAnimation { fixture.keyboard.postOnAnimation { drawn.countDown() } }
            assertTrue(drawn.await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            main { Gesture(fixture.keyboard) }.test()
        } finally { main { fixture.keyboard.release(); fixture.finish() } }
    }

    private fun <T> main(block: () -> T): T {
        val task = FutureTask { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }
}
