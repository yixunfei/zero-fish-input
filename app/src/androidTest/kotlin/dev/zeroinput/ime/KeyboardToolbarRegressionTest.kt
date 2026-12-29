package dev.zeroinput.ime

import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.core.privacy.PrivacyReason
import dev.zeroinput.ime.core.privacy.SessionPrivacy
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.testing.DeviceTouch
import dev.zeroinput.ime.ui.KeyboardAppearance
import dev.zeroinput.ime.ui.ShapeChoice
import dev.zeroinput.ime.ui.ToolbarAction
import dev.zeroinput.ime.ui.ToolbarLayout
import dev.zeroinput.ime.ui.ToolbarSpacing
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
class KeyboardToolbarRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ready = InputSessionState(privacy = SessionPrivacy(false, true, true, PrivacyReason.NONE))

    @Test fun idleCompositionAndToolsKeepTheSameHeaderAndKeyPositions() = withPanel { panel ->
        val header = onMain { toolbarHeader(panel) }
        val height = onMain { header.height }
        val keyTop = onMain { keyTop(panel) }
        onMain {
            assertTrue(height == dp(panel, 48) || height == dp(panel, 96))
            assertEquals(dp(panel, 48), checkNotNull(find(panel, UiR.string.keyboard_tools)).height)
        }
        onMain {
            panel.renderSession(ready.copy(snapshot = EngineSnapshot("ni", "ni", listOf(Candidate("public:0", "你")))))
        }
        instrumentation.waitForIdleSync()
        onMain { assertEquals(height, header.height); assertEquals(keyTop, keyTop(panel)) }
        onMain { checkNotNull(find(panel, UiR.string.keyboard_tools)).performClick() }
        instrumentation.waitForIdleSync()
        onMain { assertEquals(height, header.height); assertEquals(keyTop, keyTop(panel)) }
        onMain { panel.renderSession(ready) }
        instrumentation.waitForIdleSync()
        onMain { assertEquals(height, header.height); assertEquals(keyTop, keyTop(panel)) }
    }

    private fun keyTop(panel: ZeroInputView): Int {
        val key = visible(panel).filterIsInstance<TextView>().first { it.text.toString() == "q" }
        return IntArray(2).also(key::getLocationOnScreen)[1]
    }

    @Test fun hideControlStaysAtTheRightAndRequestsHideWithoutChangingComposition() = withPanel { panel ->
        var requests = 0
        onMain {
            panel.onHideKeyboardRequested = { requests++ }
            val hide = checkNotNull(find(panel, UiR.string.keyboard_hide))
            assertEquals(dp(panel, 48), hide.width)
            assertEquals((hide.parent as View).width, hide.right)
            hide.performClick()
            assertEquals(1, requests)
            panel.renderSession(ready.copy(snapshot = EngineSnapshot("ni", "ni", listOf(Candidate("public:0", "你")))))
        }
        instrumentation.waitForIdleSync()
        onMain {
            val hide = checkNotNull(find(panel, UiR.string.keyboard_hide))
            assertEquals((hide.parent as View).width, hide.right)
            hide.performClick()
            assertEquals(2, requests)
            assertTrue(visible(panel).filterIsInstance<TextView>().any { it.text.toString() == "你" })
        }
    }

    @Test fun narrowToolbarKeepsToolsAndAiFullyVisibleAndRestoresTheWideOrder() = withPanel { panel ->
        onMain {
            panel.setExternalInsets(true)
            fun layout(width: Int) {
                panel.measure(View.MeasureSpec.makeMeasureSpec(dp(panel, width), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(dp(panel, 680), View.MeasureSpec.AT_MOST))
                panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
            }
            val tools = checkNotNull(find(panel, UiR.string.keyboard_tools))
            val ai = checkNotNull(find(panel, UiR.string.ai_open))
            val shape = checkNotNull(find(panel, UiR.string.shape_open))
            val cipher = checkNotNull(find(panel, UiR.string.cipher_open))
            val row = tools.parent as ViewGroup
            val scroll = row.parent as HorizontalScrollView
            fun checkCipher() {
                assertTrue(cipher.isShown && cipher.isEnabled && cipher.isClickable)
                assertTrue(cipher.left >= 0 && cipher.right <= scroll.width)
                assertTrue(cipher.width >= dp(panel, 48) && cipher.height >= dp(panel, 48))
            }
            fun checkWide() {
                assertEquals(0, row.indexOfChild(shape))
                assertTrue(row.indexOfChild(ai) < row.indexOfChild(tools))
                assertTrue(tools.right <= scroll.width)
                checkCipher()
            }
            layout(411)
            checkWide()
            for (width in listOf(320, 240)) {
                layout(width)
                assertEquals(0, row.indexOfChild(tools))
                assertEquals(1, row.indexOfChild(ai))
                assertEquals(2, row.indexOfChild(cipher))
                checkCipher()
                assertEquals(0, scroll.scrollX)
                assertTrue(tools.left >= 0 && ai.right <= scroll.width)
                assertTrue(scroll.right <= checkNotNull(find(panel, UiR.string.keyboard_hide)).left)
                assertTrue(scroll.canScrollHorizontally(1))
            }
            scroll.scrollTo(row.width, 0)
            layout(411)
            checkWide()
            assertEquals(0, scroll.scrollX)
        }
    }

    @Test fun swipingTheCompactToolbarRevealsAndOpensAnOffscreenShortcut() = withPanel { panel ->
        onMain {
            panel.setExternalInsets(true)
            panel.layoutParams = panel.layoutParams.apply { width = dp(panel, 240) }
        }
        instrumentation.waitForIdleSync()
        val shortcut = onMain { checkNotNull(find(panel, UiR.string.secure_clipboard_open)) }
        val scroll = onMain { (shortcut.parent as View).parent as HorizontalScrollView }
        val (start, end, y) = onMain {
            assertTrue(shortcut.left >= scroll.width)
            val origin = IntArray(2).also(scroll::getLocationOnScreen)
            val y = origin[1] + scroll.height / 2
            val start = origin[0] + scroll.width - dp(panel, 12)
            val end = origin[0] + dp(panel, 12)
            Triple(start, end, y)
        }
        // Pause with the finger down. A fling may pass the shortcut between the visibility check and the tap.
        val down = SystemClock.uptimeMillis()
        fun touch(action: Int, x: Int) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
        touch(MotionEvent.ACTION_DOWN, start)
        for (step in 1..8) {
            SystemClock.sleep(16)
            touch(MotionEvent.ACTION_MOVE, start + (end - start) * step / 8)
        }
        SystemClock.sleep(180)
        touch(MotionEvent.ACTION_MOVE, end)
        touch(MotionEvent.ACTION_UP, end)
        ClipboardDeviceTestSupport.await("Shortcut did not scroll into view") {
            onMain { shortcut.left >= scroll.scrollX && shortcut.right <= scroll.scrollX + scroll.width }
        }
        DeviceTouch.tapVisible { shortcut }
        onMain { assertTrue(panel.isSecureClipboardOpen) }
    }

    @Test fun aiIsDirectWhenIdleAndFirstInToolsDuringComposition() = withPanel { panel ->
        capturePublicPreview("ai-entry.png")
        DeviceTouch.tapVisible { checkNotNull(find(panel, UiR.string.ai_open)) }
        capturePublicPreview("ai-workbench.png")
        onMain {
            assertTrue(panel.isAiOpen)
            panel.returnToKeyboard()
            panel.renderSession(ready.copy(snapshot = EngineSnapshot("ni", "ni", listOf(Candidate("fixture", "你")))))
        }
        DeviceTouch.tapVisible { checkNotNull(find(panel, UiR.string.keyboard_tools)) }
        tap(panel, UiR.string.ai_open)
        onMain { assertTrue(panel.isAiOpen) }
    }

    @Test fun aiToolbarEntryFitsBeforeScrollingWithAllChineseControls() = withPanel { panel ->
        onMain {
            panel.renderSession(ready.copy(engineDescriptor = dev.zeroinput.engine.api.EngineDescriptor(
                id = "public-engine", displayName = "Public engine", version = "1",
                languages = setOf(dev.zeroinput.engine.api.InputLanguage.CHINESE),
                capabilities = setOf(dev.zeroinput.engine.api.EngineCapability.CHINESE_SCRIPT,
                    dev.zeroinput.engine.api.EngineCapability.NINE_KEY_PINYIN))))
        }
        DeviceTouch.tapVisible { checkNotNull(find(panel, UiR.string.ai_open)) }
        onMain { assertTrue(panel.isAiOpen) }
    }

    @Test fun privacyRevocationMarksAiUnavailableAndRejectsStaleClicks() = withPanel { panel ->
        onMain {
            val entry = checkNotNull(find(panel, UiR.string.ai_open))
            panel.renderSession(InputSessionState(privacy = SessionPrivacy(false, true, false, PrivacyReason.INCOGNITO_MODE)))
            assertNull(find(panel, UiR.string.ai_open))
            assertNotNull(find(panel, UiR.string.ai_entry_unavailable))
            entry.performClick()
            assertFalse(panel.isAiOpen)
        }
        tap(panel, UiR.string.keyboard_tools)
        tap(panel, UiR.string.ai_entry_unavailable)
        onMain { assertNull(find(panel, UiR.string.ai_open)); assertFalse(panel.isAiOpen) }
    }

    @Test fun privacyChangeDuringAiClickCannotOpenWorkbench() = withPanel { panel ->
        onMain {
            panel.onUserInteraction = {
                panel.renderSession(InputSessionState(privacy = SessionPrivacy(false, true, false, PrivacyReason.INCOGNITO_MODE)))
            }
        }
        DeviceTouch.tapVisible { checkNotNull(find(panel, UiR.string.ai_open)) }
        onMain { assertFalse(panel.isAiOpen); assertNull(find(panel, UiR.string.ai_open)) }
    }

    @Test fun disabledAiIsLastAndOnlyRequestsSettingsWhenPrivacyAllowsIt() = withPanel { panel ->
        onMain {
            var prompts = 0
            panel.onDisabledAiRequested = { prompts++ }
            panel.renderAiFeatureEnabled(false)
            val entry = checkNotNull(find(panel, UiR.string.ai_entry_disabled))
            val row = entry.parent as ViewGroup
            assertTrue(entry.alpha < 1f && entry.isClickable && entry.isEnabled)
            assertEquals(row.childCount - 1, row.indexOfChild(entry))
            entry.performClick()
            assertEquals(1, prompts)
            assertFalse(panel.isAiOpen)
            checkNotNull(find(panel, UiR.string.keyboard_tools)).performClick()
            assertEquals(row.childCount - 1, row.indexOfChild(entry))
            entry.performClick()
            assertEquals(2, prompts)
            panel.renderSession(ready.copy(privacy = SessionPrivacy(true, false, false, PrivacyReason.PASSWORD_FIELD)))
            assertNull(find(panel, UiR.string.ai_entry_disabled))
            assertNotNull(find(panel, UiR.string.ai_entry_unavailable))
            entry.performClick()
            assertEquals(2, prompts)
            assertFalse(panel.isAiOpen)
        }
    }

    @Test fun enablingRestoresTheChosenAiPositionAndDisablingClosesThePanel() = withPanel { panel ->
        onMain {
            val layout = ToolbarLayout(order = listOf(ToolbarAction.AI, ToolbarAction.EMOJI))
            panel.applyAppearance(KeyboardAppearance(toolbar = layout))
            val entry = checkNotNull(find(panel, UiR.string.ai_open))
            val row = entry.parent as ViewGroup
            assertEquals(0, row.indexOfChild(entry))
            panel.renderAiFeatureEnabled(false)
            panel.renderAiFeatureEnabled(true)
            assertEquals(0, row.indexOfChild(entry))
            assertEquals(1f, entry.alpha, 0f)
            entry.performClick()
            assertTrue(panel.isAiOpen)
            panel.renderAiFeatureEnabled(false)
            assertFalse(panel.isAiOpen)
            assertNull(find(panel, UiR.string.ai_open))
        }
    }

    @Test fun customShortcutsKeepTheirOrderAndHiddenItemsRemainReachableInMore() = withPanel { panel ->
        onMain {
            val leading = listOf(ToolbarAction.HANDWRITING, ToolbarAction.EMOJI, ToolbarAction.MORE)
            val layout = ToolbarLayout(leading, ToolbarAction.entries.toSet() - leading, ToolbarSpacing.RELAXED)
            panel.applyAppearance(KeyboardAppearance(toolbar = layout))
            panel.setExternalInsets(true)
            panel.layoutParams = panel.layoutParams.apply { width = dp(panel, 240) }
        }
        instrumentation.waitForIdleSync()
        onMain {
            val first = checkNotNull(find(panel, UiR.string.handwriting_open))
            val second = checkNotNull(find(panel, UiR.string.expression_smileys))
            val more = checkNotNull(find(panel, UiR.string.keyboard_tools))
            assertTrue(first.left == 0 && first.right <= second.left && second.right <= more.left)
            assertEquals(dp(panel, 56), first.width)
            assertTrue(first.height >= dp(panel, 48))
            assertNull(find(panel, UiR.string.shape_open))
            assertNull(find(panel, UiR.string.ai_open))
            assertNull(find(panel, UiR.string.cipher_open))
            assertNotNull(find(panel, UiR.string.keyboard_hide))
        }
        DeviceTouch.tapVisible { checkNotNull(find(panel, UiR.string.handwriting_open)) }
        onMain { assertTrue(panel.isHandwritingOpen); panel.returnToKeyboard() }
        instrumentation.waitForIdleSync()
        DeviceTouch.tapVisible { checkNotNull(find(panel, UiR.string.keyboard_tools)) }
        onMain {
            assertNotNull(find(panel, UiR.string.ai_open))
            assertNotNull(find(panel, UiR.string.cipher_open))
            checkNotNull(find(panel, UiR.string.shape_open)).performClick()
            assertTrue(panel.isShapeLookupOpen)
        }
    }

    @Test fun toolsOpenAndRemainOpenAfterUnchangedRender() = withPanel { panel ->
        tap(panel, UiR.string.keyboard_tools)
        onMain {
            assertNotNull("Tools must expose the AI entry", find(panel, UiR.string.ai_open))
            panel.renderSession(ready)
            assertNotNull("An idle render must not close tools", find(panel, UiR.string.ai_open))
        }
        capturePublicPreview("ai-tools.png")
        tap(panel, UiR.string.ai_open)
        onMain { assertTrue(panel.isAiOpen); assertTrue(panel.isAiEditing) }
    }

    @Test fun privacyActionsAreReachableOnThePrimaryToolbar() = withPanel { panel ->
        DeviceTouch.tapVisible { checkNotNull(find(panel, UiR.string.private_draft_open)) }
        DeviceTouch.tapVisible { checkNotNull(find(panel, UiR.string.secure_clipboard_open)) }
        onMain { assertTrue(panel.isSecureClipboardOpen) }
    }

    @Test fun bothCipherEntrancesSelectTheSamePanelAndKeepStegoSeparate() = withPanel { panel ->
        val requests = mutableListOf<Boolean>()
        val opened = mutableListOf<Boolean>()
        onMain {
            panel.onCipherRequested = { carryDraft ->
                requests.add(carryDraft)
                panel.openCipher()
            }
            panel.onTextStegoVisibilityChanged = { if (it) opened.add(panel.isCipherOpen) }
        }
        DeviceTouch.tapVisible { checkNotNull(find(panel, UiR.string.cipher_open)) }
        onMain {
            assertTrue(panel.isTextStegoOpen && panel.isCipherOpen)
            assertTrue(panel.cipherPanel.isShown)
            assertFalse(panel.textStegoPanel.isShown)
            panel.openTextStego()
            assertTrue(panel.isCipherOpen)
            panel.returnToKeyboard()
            assertFalse(panel.isCipherOpen || panel.cipherPanel.isShown)
            panel.openPrivateDraft()
            panel.renderPrivateDraft("••", true, ready, busy = true, showFull = false)
            val encrypt = visible(panel).filterIsInstance<TextView>().single {
                it.text.toString() == panel.context.getString(UiR.string.private_draft_encrypt)
            }
            assertFalse(encrypt.isEnabled)
            encrypt.performClick()
            assertTrue(panel.isPrivateDraftOpen)
            panel.renderPrivateDraft("••", true, ready, busy = false, showFull = false)
            assertTrue(encrypt.isEnabled)
            encrypt.performClick()
            assertEquals(listOf(false, true), requests)
            assertTrue(panel.isCipherOpen && !panel.isPrivateDraftOpen)
            panel.closeAuxiliaryInput()
            panel.openTextStego()
            panel.openCipher()
            assertTrue(panel.isTextStegoOpen && panel.textStegoPanel.isShown)
            assertFalse(panel.isCipherOpen || panel.cipherPanel.isShown)
            assertEquals(listOf(true, true, false), opened)
        }
    }

    @Test fun sensitiveSessionHidesCipherAndIgnoresStaleShortcut() = withPanel { panel ->
        onMain {
            val cipher = checkNotNull(find(panel, UiR.string.cipher_open))
            panel.onCipherRequested = { fail("A sensitive session must reject the former shortcut") }
            panel.renderSession(ready.copy(privacy = SessionPrivacy(true, false, false, PrivacyReason.PASSWORD_FIELD)))
            assertFalse(cipher.isShown)
            cipher.performClick()
            assertFalse(panel.isCipherOpen)
        }
    }

    @Test fun privateDraftKeepsRoomForEditingNextToPreviewAndEncryption() = withPanel { panel ->
        onMain {
            panel.setExternalInsets(true)
            panel.openPrivateDraft()
            for (full in listOf(false, true)) {
                panel.renderPrivateDraft(if (full) "Sample" else "••••••", true, ready, busy = false, showFull = full)
                val labels = visible(panel).filterIsInstance<TextView>()
                val encrypt = labels.single { it.text.toString() == panel.context.getString(UiR.string.private_draft_encrypt) }
                val toggle = if (full) UiR.string.private_draft_mask else UiR.string.private_draft_preview
                val preview = labels.single { it.text.toString() == panel.context.getString(toggle) }
                val draft = labels.single { it.hint == panel.context.getString(UiR.string.private_draft_hint) }
                for ((width, height) in listOf(240 to 680, 320 to 680, 640 to 320)) {
                    panel.measure(View.MeasureSpec.makeMeasureSpec(dp(panel, width), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(dp(panel, height), View.MeasureSpec.AT_MOST))
                    panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
                    assertTrue((draft.parent as View).width >= dp(panel, 48))
                    assertTrue(preview.width >= dp(panel, 48) && encrypt.width >= dp(panel, 48))
                    assertTrue(preview.right <= encrypt.left && encrypt.right <= (encrypt.parent as View).width)
                }
            }
        }
    }

    @Test fun toolsKeepInputActionsBeforeLanguageAndKeyboardSettings() = withPanel { panel ->
        onMain {
            panel.renderCopySelectionAvailable(true)
            assertNotNull(find(panel, UiR.string.shape_open))
            assertNull(find(panel, UiR.string.secure_clipboard_copy_selection))
            checkNotNull(find(panel, UiR.string.keyboard_tools)).performClick()
        }
        instrumentation.waitForIdleSync()
        onMain {
            val controls = listOf(
                UiR.string.secure_clipboard_copy_selection,
                UiR.string.ai_open,
                UiR.string.handwriting_open,
                UiR.string.language_switch,
                UiR.string.keyboard_placement,
                UiR.string.keyboard_settings,
                UiR.string.secure_clipboard_open,
                UiR.string.expression_smileys,
            ).map { checkNotNull(find(panel, it)) }
            assertNull(find(panel, UiR.string.shape_open))
            val row = controls.first().parent as ViewGroup
            assertTrue(controls.zipWithNext().all { (left, right) ->
                row.indexOfChild(left) < row.indexOfChild(right)
            })
        }
    }

    @Test fun toolsOpenWhileAiCandidatesExistAndReachOtherPanels() = withPanel { panel ->
        tap(panel, UiR.string.ai_open)
        onMain {
            assertTrue(panel.isAiOpen)
            panel.renderAiDraft("ni", ready.copy(snapshot = EngineSnapshot("ni", "ni", listOf(Candidate("fixture", "你")))))
        }
        tap(panel, UiR.string.keyboard_tools)
        onMain { assertNotNull("AI candidates must yield to tools", find(panel, UiR.string.secure_clipboard_open)) }
        tap(panel, UiR.string.secure_clipboard_open)
        onMain { assertFalse(panel.isAiOpen); assertNotNull(find(panel, UiR.string.keyboard_return)) }
    }

    @Test fun secondaryPanelControlsRemainVisible() = withPanel { panel ->
        onMain {
            val emoji = checkNotNull(find(panel, UiR.string.expression_smileys))
            emoji.requestRectangleOnScreen(android.graphics.Rect(0, 0, emoji.width, emoji.height), true)
        }
        tap(panel, UiR.string.expression_smileys)
        onMain {
            assertNotNull("Secondary panels keep their toolbar", find(panel, UiR.string.keyboard_return))
        }
        tap(panel, UiR.string.keyboard_return)
        onMain { assertNotNull(find(panel, UiR.string.keyboard_tools)) }
    }

    @Test fun refreshedShapeResultsRejectTouchesFromThePreviousList() = withPanel { panel ->
        val chosen = mutableListOf<String>()
        tap(panel, UiR.string.shape_open)
        onMain {
            panel.onShapeChoice = { _, value, current ->
                assertTrue(current())
                chosen.add(value)
                panel.renderShapeLookup("qing", null, listOf(ShapeChoice("青", "qīng")), false, false)
                assertFalse("Even identical results belong to the new list", current())
            }
            panel.renderShapeLookup("", null, listOf(ShapeChoice("青")), false, false)
        }
        instrumentation.waitForIdleSync()
        val cell = onMain { visible(panel).single { it.contentDescription == "青" } }
        val down = SystemClock.uptimeMillis()
        onMain {
            touchShapeCell(cell, MotionEvent.ACTION_DOWN, down)
            panel.renderShapeLookup("qing", null, listOf(ShapeChoice("青", "qīng")), false, false)
        }
        instrumentation.waitForIdleSync()
        onMain {
            touchShapeCell(cell, MotionEvent.ACTION_UP, down)
            assertTrue(chosen.isEmpty())
            val current = visible(panel).single { it.contentDescription == "青 qīng" }
            current.performClick()
            assertEquals(listOf("青"), chosen)
        }
    }

    @Test fun pendingShapeResetSurvivesOnlyTheSameQueryFinishing() = withPanel { panel ->
        tap(panel, UiR.string.shape_open)
        var resets = 0
        onMain {
            panel.onShapeReset = { resets++ }
            panel.renderShapeLookup("qing", null, emptyList(), loading = true, failed = false)
        }
        instrumentation.waitForIdleSync()
        fun tapBeforeRender(query: String) {
            onMain {
                val reset = checkNotNull(find(panel, UiR.string.shape_reset))
                val down = SystemClock.uptimeMillis()
                touchShapeCell(reset, MotionEvent.ACTION_DOWN, down)
                touchShapeCell(reset, MotionEvent.ACTION_UP, down)
                assertEquals(0, resets)
                panel.renderShapeLookup(query, null, listOf(ShapeChoice("青", "qīng")), false, false)
            }
            instrumentation.waitForIdleSync()
        }
        tapBeforeRender("qin")
        assertEquals(0, resets)
        onMain { panel.renderShapeLookup("qing", null, emptyList(), loading = true, failed = false) }
        tapBeforeRender("qing")
        assertEquals(1, resets)
    }

    private fun touchShapeCell(view: View, action: Int, down: Long) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 2f, 2f, 0)
        try { view.onTouchEvent(event) } finally { event.recycle() }
    }

    private fun withPanel(test: (ZeroInputView) -> Unit) {
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
        try {
            onMain { activity.keyboard.renderSession(ready) }
            instrumentation.waitForIdleSync()
            test(activity.keyboard)
        } finally { onMain { activity.keyboard.release(); activity.finish() } }
    }

    private fun tap(panel: ZeroInputView, label: Int) {
        onMain {
            val target = checkNotNull(find(panel, label))
            val row = target.parent as? ViewGroup
            val scroll = row?.parent as? HorizontalScrollView
            if (scroll != null) {
                val offset = (target.left + target.width / 2 - scroll.width / 2).coerceAtLeast(0)
                scroll.scrollTo(offset, 0)
            }
        }
        DeviceTouch.tapVisible { checkNotNull(find(panel, label)) }
    }

    private fun capturePublicPreview(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureAiEntry") != "true") return
        instrumentation.waitForIdleSync()
        android.os.SystemClock.sleep(200)
        // This class only captures its attached, empty preview, with fixed public metadata.
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            val folder = java.io.File(instrumentation.targetContext.getExternalFilesDir(null), "ai-entry-fixtures").apply { mkdirs() }
            java.io.File(folder, name).outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        } finally { image.recycle() }
    }

    private fun find(root: View, label: Int): View? = visible(root).firstOrNull {
        it.contentDescription == it.context.getString(label)
    }
    private fun toolbarHeader(panel: ZeroInputView): View {
        val tool = checkNotNull(find(panel, UiR.string.keyboard_tools))
        val scroll = (tool.parent as View).parent as HorizontalScrollView
        return scroll.parent as View
    }
    private fun dp(view: View, value: Int) = (value * view.resources.displayMetrics.density).toInt()
    private fun visible(root: View): List<View> = if (!root.isShown) emptyList() else
        listOf(root) + if (root is ViewGroup) (0 until root.childCount).flatMap { visible(root.getChildAt(it)) } else emptyList()
    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }
}
