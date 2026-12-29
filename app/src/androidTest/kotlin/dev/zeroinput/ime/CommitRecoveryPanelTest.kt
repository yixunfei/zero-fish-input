package dev.zeroinput.ime

import android.content.Intent
import android.content.res.Configuration
import android.os.SystemClock
import android.text.InputType
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.core.InputSessionController
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import dev.zeroinput.ime.input.AndroidEditorConnection
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.ui.ZeroInputView
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
class CommitRecoveryPanelTest {
    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledRecoveryCannotRetryOrDiscardARejectedEdit() = withEditor { panel, controller, editor ->
        editor.result = CommitTextResult.REJECTED
        Device.onMain { submitHello(controller) }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        for (id in listOf(UiR.string.commit_discard, UiR.string.commit_retry)) {
            Device.onMain {
                val button = checkNotNull(label(panel, id))
                touch(button, SystemClock.uptimeMillis(), MotionEvent.ACTION_DOWN)
                button.dispatchCancelledLift()
            }
            instrumentation.waitForIdleSync()
            Device.onMain {
                assertEquals(1, editor.attempts)
                assertEquals(CommitTextResult.REJECTED, controller.state.commitFailure)
            }
        }
        Device.onMain {
            editor.result = CommitTextResult.ACCEPTED
            assertTrue(checkNotNull(label(panel, UiR.string.commit_retry)).performClick())
            assertEquals(2, editor.attempts)
            assertNull(controller.state.commitFailure)
        }
    }

    @Test fun heldRetryCannotSubmitAReplacementEditorsPendingCommit() = withEditor { panel, controller, editor ->
        editor.result = CommitTextResult.REJECTED
        Device.onMain { submitHello(controller) }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        lateinit var pending: InputSessionState
        var attempts = 0
        Device.onMain {
            val retry = checkNotNull(label(panel, UiR.string.commit_retry))
            val start = SystemClock.uptimeMillis()
            touch(retry, start, MotionEvent.ACTION_DOWN)
            startEditor(controller, InputType.TYPE_CLASS_TEXT)
            submitHello(controller)
            pending = controller.state
            attempts = editor.attempts
            editor.result = CommitTextResult.ACCEPTED
            touch(retry, start, MotionEvent.ACTION_UP)
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Device.onMain {
            assertEquals(attempts, editor.attempts)
            assertTrue(pending === controller.state)
            val retry = checkNotNull(label(panel, UiR.string.commit_retry))
            assertTrue(retry.performClick())
            assertEquals(attempts + 1, editor.attempts)
            assertNull(controller.state.commitFailure)
        }
    }

    @Test fun onlyAFreshPressCanEndAnUncertainEditAfterGestureCancellation() = withEditor { panel, controller, editor ->
        editor.result = CommitTextResult.UNKNOWN
        Device.onMain { submitHello(controller) }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        for (cancel in listOf(true, false)) {
            Device.onMain {
                val end = checkNotNull(label(panel, UiR.string.commit_end_wait))
                val start = SystemClock.uptimeMillis()
                touch(end, start, MotionEvent.ACTION_DOWN)
                if (cancel) panel.cancelPendingGestures() else panel.renderSession(controller.state)
                touch(end, start, MotionEvent.ACTION_UP)
            }
            instrumentation.waitForIdleSync()
            Device.onMain {
                assertEquals(if (cancel) CommitTextResult.UNKNOWN else null, controller.state.commitFailure)
                assertEquals(1, editor.attempts)
            }
        }
    }

    @Test fun queuedDiscardCannotCancelANewlyRejectedRetry() = withEditor { panel, controller, editor ->
        editor.result = CommitTextResult.REJECTED
        Device.onMain { submitHello(controller) }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        lateinit var pending: InputSessionState
        Device.onMain {
            val discard = checkNotNull(label(panel, UiR.string.commit_discard))
            val start = SystemClock.uptimeMillis()
            touch(discard, start, MotionEvent.ACTION_DOWN)
            touch(discard, start, MotionEvent.ACTION_UP)
            controller.handle(InputCommand.Space)
            pending = controller.state
            assertEquals(CommitTextResult.REJECTED, pending.commitFailure)
            assertEquals(2, editor.attempts)
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        Device.onMain {
            assertTrue(pending === controller.state)
            assertTrue(checkNotNull(label(panel, UiR.string.commit_discard)).performClick())
            assertNull(controller.state.commitFailure)
        }
    }

    @Test fun glideWaitsForRecoveryAndDoesNotRestoreAnOldChoice() = withEditor { panel, controller, editor ->
        Device.onMain {
            panel.configureGlide(true)
            for (result in listOf(CommitTextResult.REJECTED, CommitTextResult.UNKNOWN)) {
                assertNotNull(panel.availableGlideLayout)
                panel.beginGlideRecognition()
                assertNotNull(label(panel, UiR.string.glide_recognizing))
                editor.result = result
                submitHello(controller)
                assertNull(panel.availableGlideLayout)
                panel.configureGlide(true)
                assertNull(panel.availableGlideLayout)
                panel.beginGlideRecognition()
                controller.handle(InputCommand.Backspace)
                assertNotNull(panel.availableGlideLayout)
                assertNull(label(panel, UiR.string.glide_recognizing))
            }
        }
    }

    private fun touch(view: View, start: Long, action: Int) {
        assertTrue(view.width > 0 && view.height > 0)
        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, view.width / 2f, view.height / 2f, 0)
        try { assertTrue(view.dispatchTouchEvent(event)) } finally { event.recycle() }
    }

    @Test fun dictationWaitsUntilTheFailedEditIsResolved() = withEditor { panel, controller, editor ->
        Device.onMain {
            panel.renderDictationAvailability(true)
            for (result in listOf(CommitTextResult.REJECTED, CommitTextResult.UNKNOWN)) {
                assertTrue(panel.dictationSurfaceAvailable)
                editor.result = result
                submitHello(controller)
                assertEquals(result, controller.state.commitFailure)
                assertFalse(panel.dictationSurfaceAvailable)
                val pending = controller.state
                val attempts = editor.attempts
                assertEquals(CommitTextResult.REJECTED, controller.commitLocalDictation("听写"))
                assertSame(pending, controller.state)
                assertEquals(attempts, editor.attempts)
                panel.renderDictationAvailability(false)
                panel.renderDictationAvailability(true)
                assertFalse(panel.dictationSurfaceAvailable)
                controller.handle(InputCommand.Backspace)
                assertTrue(panel.dictationSurfaceAvailable)
            }
        }
    }

    @Test fun rejectedCommitRemainsActionableAndRetriesTheOriginalCandidateOnce() = withEditor { panel, controller, editor ->
        editor.result = CommitTextResult.REJECTED
        Device.onMain { submitHello(controller) }
        SystemClock.sleep(3_800)
        Device.onMain {
            assertNotNull(label(panel, UiR.string.commit_recovery_rejected))
            val retry = checkNotNull(label(panel, UiR.string.commit_retry))
            assertTrue(retry.isClickable && retry.isFocusable)
            assertEquals(retry.context.getString(UiR.string.commit_retry_description), retry.contentDescription)
            controller.handle(InputCommand.Text("m"))
            assertEquals(1, editor.attempts)
            editor.result = CommitTextResult.ACCEPTED
            assertTrue(retry.performClick())
            retry.performClick()
            assertEquals(2, editor.attempts)
            assertEquals("你好", editor.received)
            assertNull(label(panel, UiR.string.commit_retry))
            controller.handle(InputCommand.Text("n"))
            assertTrue(controller.state.snapshot.isComposing)
        }
    }

    @Test fun unknownCommitCanOnlyBeDismissedAndOldActionsDisappearOnEditorChange() = withEditor { panel, controller, editor ->
        editor.result = CommitTextResult.UNKNOWN
        Device.onMain { submitHello(controller) }
        SystemClock.sleep(3_800)
        Device.onMain {
            assertNotNull(label(panel, UiR.string.commit_recovery_uncertain))
            assertNull(label(panel, UiR.string.commit_retry))
            controller.handle(InputCommand.Text("m"))
            controller.handle(InputCommand.Space)
            assertEquals("你好", editor.received)
            assertEquals(1, editor.attempts)
            val end = checkNotNull(label(panel, UiR.string.commit_end_wait))
            assertTrue(end.isClickable && end.isFocusable)
            assertTrue(end.performClick())
            assertEquals("你好", editor.received)
            assertNull(label(panel, UiR.string.commit_end_wait))

            editor.result = CommitTextResult.REJECTED
            submitHello(controller)
            val discard = checkNotNull(label(panel, UiR.string.commit_discard))
            discard.performClick()
            assertNull(label(panel, UiR.string.commit_discard))
            submitHello(controller)
            startEditor(controller, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            assertNull(label(panel, UiR.string.commit_retry))
            discard.performClick()
            assertEquals(3, editor.attempts)
            assertEquals("你好", editor.received)
        }
    }

    @Test fun bothOutcomesFitTheExistingHeaderAtLargeFontSizes() = Device.onMain {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        for (locale in listOf(Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH)) {
            for (night in listOf(false, true)) for ((width, height) in listOf(240 to 320, 360 to 640, 620 to 280)) {
                val config = Configuration(base.resources.configuration).apply {
                    setLocale(locale)
                    fontScale = 1.5f
                    uiMode = if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                }
                val context = ContextThemeWrapper(base.createConfigurationContext(config), R.style.Theme_ZeroInput)
                val panel = ZeroInputView(context)
                val density = panel.resources.displayMetrics.density
                fun measure() {
                    panel.measure(View.MeasureSpec.makeMeasureSpec((width * density).toInt(), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec((height * density).toInt(), View.MeasureSpec.AT_MOST))
                    panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
                }
                measure()
                val normalHeight = panel.measuredHeight
                val compact = width == 240
                val rejected = listOf(
                    if (compact) UiR.string.commit_recovery_rejected_compact else UiR.string.commit_recovery_rejected,
                    if (compact) UiR.string.commit_retry_compact else UiR.string.commit_retry,
                    if (compact) UiR.string.commit_discard_compact else UiR.string.commit_discard,
                )
                val unknown = listOf(
                    if (compact) UiR.string.commit_recovery_uncertain_compact else UiR.string.commit_recovery_uncertain,
                    UiR.string.commit_end_wait,
                )
                val outcomes = mapOf(
                    CommitTextResult.REJECTED to rejected,
                    CommitTextResult.UNKNOWN to unknown,
                )
                for ((outcome, labels) in outcomes) {
                    panel.renderSession(InputSessionState(commitFailure = outcome))
                    measure()
                    assertEquals(normalHeight, panel.measuredHeight)
                    for (id in labels) {
                        val item = checkNotNull(label(panel, id))
                        val layout = checkNotNull(item.layout)
                        val name = "${locale.language} $width x $height ${item.text} " +
                            "layout=${layout.width}x${layout.height} view=${item.width}x${item.height}"
                        assertTrue(name, layout.height <= item.height - item.compoundPaddingTop - item.compoundPaddingBottom)
                        assertEquals(name, item.text.length, layout.getLineEnd(layout.lineCount - 1))
                    }
                }
                panel.release()
            }
        }
    }

    private fun withEditor(block: (ZeroInputView, InputSessionController, ControlledEditor) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val graph = (context.applicationContext as ZeroInputApplication).graph
        val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val fixture = instrumentation.startActivitySync(Intent(context, KeyboardPreviewFixtureActivity::class.java)
            .putExtra("night", mode == Configuration.UI_MODE_NIGHT_YES)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
        val panel = fixture.keyboard
        val editor = ControlledEditor(panel)
        val controller = InputSessionController(AndroidEditorConnection(current = { editor }), graph::createImmediateEngine,
            graph.personalization, onStateChanged = panel::renderSession)
        try {
            Device.onMain {
                assertEquals(mode, panel.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
                panel.onCommitRecoveryRequested = controller::recoverPendingCommit
                startEditor(controller, InputType.TYPE_CLASS_TEXT)
            }
            block(panel, controller, editor)
        } finally {
            Device.onMain { controller.close(); panel.release(); fixture.finish() }
        }
    }

    private fun startEditor(controller: InputSessionController, type: Int) {
        val info = EditorInfo().apply { inputType = type }
        controller.start(info, InputLanguage.CHINESE, PrivacyConfiguration(learningEnabled = false))
    }

    private fun submitHello(controller: InputSessionController) {
        "nihao".forEach { controller.handle(InputCommand.Text(it.toString())) }
        val index = controller.state.snapshot.candidates.indexOfFirst { it.text == "你好" }
        assertTrue(index >= 0)
        controller.handle(InputCommand.SelectCandidate(index))
    }

    private fun label(panel: ZeroInputView, resource: Int): TextView? = descendants(panel).filterIsInstance<TextView>()
        .firstOrNull { it.text.toString() == panel.context.getString(resource) &&
            generateSequence<View>(it) { view -> view.parent as? View }.all { view -> view.visibility == View.VISIBLE } }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) repeat(view.childCount) { yieldAll(descendants(view.getChildAt(it))) }
    }

    private class ControlledEditor(view: View) : BaseInputConnection(view, false) {
        var result = CommitTextResult.ACCEPTED
        var attempts = 0
        var received = ""
        override fun setComposingText(text: CharSequence, newCursorPosition: Int) = true
        override fun finishComposingText() = true
        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
            attempts++
            if (result == CommitTextResult.REJECTED) return false
            received += text
            check(result == CommitTextResult.ACCEPTED) { "Public editor receipt fixture" }
            return true
        }
    }
}
