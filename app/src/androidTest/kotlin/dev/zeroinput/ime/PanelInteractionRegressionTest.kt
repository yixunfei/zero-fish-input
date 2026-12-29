package dev.zeroinput.ime

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.engine.api.PageDirection
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.core.privacy.PrivacyReason
import dev.zeroinput.ime.core.privacy.SessionPrivacy
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.KeyboardLayoutHost
import dev.zeroinput.ime.ui.KeyboardPlacement
import dev.zeroinput.ime.ui.KeyboardPlacementMode
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
class PanelInteractionRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun heldBackspaceCannotResumeAfterAPrivateSaveFails() = withAttachedPanel { panel ->
        onMain {
            val router = HardwareKeyRouter(panel::dispatchKeyboardAction)
            panel.onCancelHardwareKeys = router::cancel
            panel.openPrivateDraft()
            var edits = 0
            fun render(busy: Boolean) {
                panel.renderPrivateDraft("••••", true, InputSessionState(), busy, showFull = false)
            }
            panel.onKeyboardAction = {
                assertEquals(KeyboardAction.Backspace, it)
                edits++
            }
            fun press(start: Long) = KeyEvent(start, start, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL, 0)
                .also { assertTrue(router.down(it, true, true, false)) }
            fun repeatKey(held: KeyEvent, count: Int) {
                val event = KeyEvent.changeTimeRepeat(held, held.downTime + 100L * count, count)
                assertTrue(router.down(event, true, true, false))
            }
            fun release(held: KeyEvent) {
                assertEquals(HardwareKeyRouter.Release.CONSUME, router.up(KeyEvent.changeAction(held, KeyEvent.ACTION_UP)))
            }
            render(false)
            val before = press(100)
            render(false)
            repeatKey(before, 1)
            assertEquals(2, edits)
            render(true)
            repeatKey(before, 2)
            assertEquals("The old hold was still dispatched during saving", 2, edits)
            render(false)
            repeatKey(before, 3)
            release(before)
            assertEquals("A hold survived the save", 2, edits)
            render(true)
            val during = press(400)
            val beforeResume = edits
            render(false)
            repeatKey(during, 1)
            release(during)
            assertEquals("A press during saving reached the restored draft", beforeResume, edits)
            val fresh = press(600)
            repeatKey(fresh, 1)
            release(fresh)
            assertEquals(beforeResume + 2, edits)
        }
    }

    @Test fun pressedLetterCannotSurviveAPrivateSaveOrStartWhileSaving() = withAttachedPanel { panel ->
        var letters = 0
        fun render(busy: Boolean) = panel.renderPrivateDraft("••", true, InputSessionState(), busy, showFull = false)
        onMain {
            panel.openPrivateDraft()
            render(false)
            panel.onKeyboardAction = { letters++ }
        }
        instrumentation.waitForIdleSync()
        onMain {
            val letter = descendants(panel).first { it.isShown && it.contentDescription == "a" }
            fun touch(action: Int) {
                val now = SystemClock.uptimeMillis()
                val event = MotionEvent.obtain(now, now, action, letter.width / 2f, letter.height / 2f, 0)
                try { assertTrue(letter.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            for (startBusy in listOf(false, true)) {
                render(startBusy)
                touch(MotionEvent.ACTION_DOWN)
                if (!startBusy) render(true)
                render(false)
                touch(MotionEvent.ACTION_UP)
                assertEquals(0, letters)
            }
            touch(MotionEvent.ACTION_DOWN)
            render(false)
            touch(MotionEvent.ACTION_UP)
            assertEquals(1, letters)
        }
    }

    @Test fun queuedPrivateActionsCannotRunOnARestoredOrReplacementDraft() = withAttachedPanel { panel ->
        var commands = 0
        fun render(busy: Boolean) = panel.renderPrivateDraft("••", true, InputSessionState(), busy, showFull = false)
        onMain {
            panel.onPrivateDraftPreview = { commands++ }
            panel.onCipherRequested = { commands++ }
            panel.onPrivateDraftFinished = { commands++ }
            panel.openPrivateDraft()
            render(false)
        }
        instrumentation.waitForIdleSync()
        val actions = listOf(UiR.string.private_draft_preview, UiR.string.private_draft_encrypt, UiR.string.private_draft_save_close,
            UiR.string.private_draft_save_submit, UiR.string.private_draft_submit_only)
        fun queueClicks() {
            for (id in actions) {
                val button = visibleButton(panel, id)
                val time = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(time, time, action, button.width / 2f, button.height / 2f, 0)
                    try { assertTrue(button.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
            }
        }
        for (replace in listOf(false, true)) {
            onMain {
                queueClicks()
                if (replace) {
                    panel.returnToKeyboard()
                    panel.openPrivateDraft()
                } else render(true)
                render(false)
            }
            instrumentation.waitForIdleSync()
            onMain { assertEquals(0, commands) }
        }
        onMain { queueClicks() }
        instrumentation.waitForIdleSync()
        onMain { assertEquals(actions.size, commands) }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledPasteConfirmationCannotRequestInsertion() = withAttachedPanel { panel ->
        var confirmations = 0
        onMain {
            panel.onPasteConfirmed = { confirmations++ }
            panel.renderSecureClipboard(true, emptyList())
            panel.renderPasteConfirmation(true)
        }
        instrumentation.waitForIdleSync()
        val confirm = onMain { visibleButton(panel, UiR.string.secure_clipboard_confirm_paste) }
        verifyCancelledPress(listOf(confirm)) { confirmations }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledSendCannotSubmitAnAiDraft() = withAttachedPanel { panel ->
        var sends = 0
        onMain {
            val editor = InputSessionState(privacy = SessionPrivacy(false, true, true, PrivacyReason.NONE))
            panel.onAiSubmit = { _, _, _ -> sends++ }
            panel.renderSession(editor)
            click(panel, UiR.string.ai_open)
            panel.renderAiDraft("public fixture", editor)
        }
        instrumentation.waitForIdleSync()
        val send = onMain { visibleButton(panel, UiR.string.ai_submit) }
        verifyCancelledPress(listOf(send)) { sends }
    }

    private fun visibleButton(panel: ZeroInputView, id: Int) = descendants(panel).filterIsInstance<TextView>()
        .single { it.isShown && it.isClickable && it.text.toString() == panel.context.getString(id) }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledPrivateActionsCannotRevealOrSubmitTheDraft() = withAttachedPanel { panel ->
        var commands = 0
        onMain {
            panel.onPrivateDraftPreview = { commands++ }
            panel.onCipherRequested = { commands++ }
            panel.onPrivateDraftFinished = { commands++ }
            panel.openPrivateDraft()
            panel.renderPrivateDraft("••", true, InputSessionState(), busy = false, showFull = false)
        }
        instrumentation.waitForIdleSync()
        val controls = onMain {
            listOf(UiR.string.private_draft_preview, UiR.string.private_draft_encrypt, UiR.string.private_draft_save_close,
                UiR.string.private_draft_save_submit, UiR.string.private_draft_submit_only).map { visibleButton(panel, it) }
        }
        verifyCancelledPress(controls) { commands }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledHandwritingButtonsDoNotEditTheField() = withAttachedPanel { panel ->
        var edits = 0
        onMain {
            click(panel, UiR.string.keyboard_tools)
            click(panel, UiR.string.handwriting_open)
            panel.onKeyboardAction = { edits++ }
        }
        instrumentation.waitForIdleSync()
        val controls = onMain {
            listOf(UiR.string.handwriting_delete, UiR.string.handwriting_enter, UiR.string.handwriting_space)
                .map { find(panel, it) }
        }
        verifyCancelledPress(controls) { edits }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun cancellingOneFingerLeavesTheOtherButtonPressed() = withAttachedPanel { panel ->
        var previews = 0
        var hides = 0
        onMain {
            panel.onPrivateDraftPreview = { previews++ }
            panel.onHideKeyboardRequested = { hides++ }
            panel.openPrivateDraft()
            panel.renderPrivateDraft("••", true, InputSessionState(), busy = false, showFull = false)
        }
        instrumentation.waitForIdleSync()
        onMain {
            val hide = find(panel, UiR.string.keyboard_hide)
            val preview = visibleButton(panel, UiR.string.private_draft_preview)
            val fingers = Array(2) { i -> MotionEvent.PointerProperties().apply { id = i } }
            val points = arrayOf(hide, preview).map { button ->
                val bounds = Rect(0, 0, button.width, button.height)
                panel.offsetDescendantRectToMyCoords(button, bounds)
                MotionEvent.PointerCoords().apply { x = bounds.exactCenterX(); y = bounds.exactCenterY() }
            }.toTypedArray()
            val time = SystemClock.uptimeMillis()
            fun send(action: Int, count: Int, flags: Int = 0) {
                val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, count, fingers, points,
                    0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, flags)
                try { assertTrue(panel.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            send(MotionEvent.ACTION_DOWN, 1)
            send(MotionEvent.ACTION_POINTER_DOWN or second, 2)
            assertTrue(preview.isPressed)
            send(MotionEvent.ACTION_POINTER_UP or second, 2, MotionEvent.FLAG_CANCELED)
            send(MotionEvent.ACTION_UP, 1)
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertEquals(0, previews)
            assertEquals(1, hides)
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledToolbarPressCannotHideTheKeyboard() = withAttachedPanel { panel ->
        var hides = 0
        val hide = onMain {
            panel.onHideKeyboardRequested = { hides++ }
            find(panel, UiR.string.keyboard_hide)
        }
        verifyCancelledPress(listOf(hide)) { hides }
    }

    @androidx.annotation.RequiresApi(33)
    private fun verifyCancelledPress(controls: List<View>, count: () -> Int) {
        for (cancel in listOf(true, false)) {
            onMain {
                for (control in controls) {
                    assertTrue(control.isShown && control.isEnabled && control.width > 0 && control.height > 0)
                    val time = SystemClock.uptimeMillis()
                    fun send(action: Int) {
                        val event = MotionEvent.obtain(time, time, action, control.width / 2f, control.height / 2f, 0)
                        try { assertTrue(control.dispatchTouchEvent(event)) } finally { event.recycle() }
                    }
                    send(MotionEvent.ACTION_DOWN)
                    if (cancel) control.dispatchCancelledLift() else send(MotionEvent.ACTION_UP)
                }
            }
            instrumentation.waitForIdleSync()
            onMain { assertEquals(if (cancel) 0 else controls.size, count()) }
        }
    }

    @Test fun internalLanguageSurvivesExternalRendersAndClosingSearchRestoresTheEditorLanguage() = onMain {
        val context = android.view.ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_ZeroInput_InputMethod)
        val panel = ZeroInputView(context)
        val editor = InputSessionState(language = dev.zeroinput.engine.api.InputLanguage.CHINESE)
        panel.renderSession(editor)
        click(panel, UiR.string.expression_smileys)
        click(panel, UiR.string.expression_search_input)
        panel.renderSearchDraft("test", InputSessionState(language = dev.zeroinput.engine.api.InputLanguage.ENGLISH))
        panel.renderSession(editor)
        fun keyLabels() = descendants(panel).filterIsInstance<dev.zeroinput.ime.ui.KeyboardPanel>()
            .flatMap(::descendants).filterIsInstance<android.widget.TextView>().map { it.text.toString() }
        assertTrue("External updates must not replace the search language", "En" in keyLabels())
        click(panel, UiR.string.expression_close_search)
        assertTrue("Closing search restores the external editor language", "中" in keyLabels())
        panel.release()
    }

    @Test fun handwritingAndExpressionExpansionEscapesThePreviousCollapsedWindow() = onMain {
        val context = android.view.ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_ZeroInput_InputMethod)
        for (mode in KeyboardPlacementMode.entries) {
            val panel = ZeroInputView(context)
            val host = KeyboardLayoutHost(context, panel)
            host.applyPlacement(KeyboardPlacement(mode))
            measure(host)
            // Handwriting is a secondary tool: the tools row must be opened first.
            click(panel, UiR.string.keyboard_tools)
            click(panel, UiR.string.handwriting_open)
            measure(host)
            val compact = panel.height
            click(panel, UiR.string.handwriting_fullscreen)
            measure(host)
            assertTrue("Fullscreen must enlarge the actual writing surface", panel.height > compact + dp(panel, 150))
            assertTrue(panel.height >= dp(panel, 700))
            assertTrue(host.inputBounds().bottom <= host.height)
            click(panel, UiR.string.handwriting_exit_fullscreen)
            measure(host)
            assertEquals(compact, panel.height)
            click(panel, UiR.string.expression_smileys)
            measure(host)
            val small = panel.height
            click(panel, UiR.string.panel_expand)
            measure(host)
            assertTrue(panel.height > small)
            assertTrue(panel.height >= dp(panel, 400))
            val action = find(panel, UiR.string.panel_collapse)
            val rect = Rect(0, 0, action.width, action.height)
            panel.offsetDescendantRectToMyCoords(action, rect)
            assertTrue(rect.right <= panel.width && rect.bottom <= panel.height)
            click(panel, UiR.string.panel_collapse)
            measure(host)
            assertEquals(small, panel.height)
            host.release()
            panel.release()
        }
    }

    @Test fun candidatesPrefetchAndAppendWithoutRefreshingOrJumpingTheViewport() = withAttachedPanel { panel ->
        var count = 8
        var requests = 0
        fun snapshot() = EngineSnapshot("ni", "ni", List(count) { Candidate("row:$it", "候选$it") }, hasNextPage = count < 80)
        lateinit var grid: RecyclerView
        var fullRefreshes = 0
        onMain {
            panel.renderSession(InputSessionState(snapshot = snapshot()))
            panel.onCandidatePageChanged = { direction ->
                assertEquals(PageDirection.NEXT, direction)
                requests++
                count += 8
                panel.renderSession(InputSessionState(snapshot = snapshot()))
            }
            click(panel, UiR.string.expand_candidates)
            grid = descendants(panel).filterIsInstance<RecyclerView>().first { it.isShown }
            checkNotNull(grid.adapter).registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                override fun onChanged() { fullRefreshes++ }
            })
        }
        await { count >= 16 && grid.childCount > 0 }
        instrumentation.waitForIdleSync()
        onMain {
            assertTrue(requests > 0)
            assertEquals(0, fullRefreshes)
            val layout = grid.layoutManager as GridLayoutManager
            assertEquals("Prefetch must not jump to the appended page", 0, layout.findFirstVisibleItemPosition())
            val position = layout.findFirstVisibleItemPosition()
            val top = checkNotNull(layout.findViewByPosition(position)).top
            count += 8
            panel.renderSession(InputSessionState(snapshot = snapshot()))
            grid.measure(View.MeasureSpec.makeMeasureSpec(grid.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(grid.height, View.MeasureSpec.EXACTLY))
            grid.layout(grid.left, grid.top, grid.right, grid.bottom)
            assertEquals(position, layout.findFirstVisibleItemPosition())
            assertEquals(top, checkNotNull(layout.findViewByPosition(position)).top)
            assertEquals(0, fullRefreshes)
            grid.fling(0, 1800)
            assertEquals(RecyclerView.SCROLL_STATE_SETTLING, grid.scrollState)
            count += 8
            panel.renderSession(InputSessionState(snapshot = snapshot()))
            assertEquals("Appending during a fling must retain its motion", RecyclerView.SCROLL_STATE_SETTLING, grid.scrollState)
        }
        await { (grid.layoutManager as GridLayoutManager).findFirstVisibleItemPosition() > 0 }
    }

    private fun withAttachedPanel(action: (ZeroInputView) -> Unit) {
        val mode = instrumentation.targetContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, KeyboardPreviewFixtureActivity::class.java)
            .putExtra("night", mode == Configuration.UI_MODE_NIGHT_YES)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
        try {
            instrumentation.waitForIdleSync()
            assertEquals(mode, activity.keyboard.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
            action(activity.keyboard)
        }
        finally { onMain { activity.keyboard.release(); activity.finish() } }
    }

    private fun measure(view: View) {
        view.measure(View.MeasureSpec.makeMeasureSpec(dp(view, 411), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(view, 800), View.MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun click(view: View, id: Int) { find(view, id).performClick() }
    private fun find(view: View, id: Int) = descendants(view).first {
        it.visibility == View.VISIBLE && it.contentDescription == view.context.getString(id)
    }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun dp(view: View, value: Int) = (value * view.resources.displayMetrics.density).toInt()
    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8000
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(40)
        }
        fail("Public panel fixture did not reach the expected state")
    }
    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }
}
