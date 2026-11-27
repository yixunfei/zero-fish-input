package dev.zeroinput.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.core.privacy.PrivacyReason
import dev.zeroinput.ime.core.privacy.SessionPrivacy
import dev.zeroinput.ime.ui.KeyboardAppearance
import dev.zeroinput.ime.ui.KeyboardPanel
import dev.zeroinput.ime.ui.StegoField
import dev.zeroinput.ime.ui.StegoFieldUi
import dev.zeroinput.ime.ui.StegoUiState
import dev.zeroinput.ime.ui.WorkPanelDensity
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
class WorkPanelLayoutTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val snapshot = EngineSnapshot("nihao", "nihao", listOf(Candidate("sample", "你好")))

    @Test fun ordinaryKeyboardLayoutsAndOtherPanelsDoNotConstructStegoViews() = instrumentation.runOnMainSync {
        for (landscape in listOf(false, true)) {
            val panel = ZeroInputView(styledContext(night = landscape, landscape = landscape))
            fun assertUncreated() {
                assertNull(panel.existingTextStegoPanel)
                assertNull(panel.existingTextStegoDraft)
            }
            try {
                assertUncreated()
                panel.renderSession(InputSessionState(snapshot = snapshot))
                panel.setCandidatesExpanded(true)
                panel.returnToKeyboard()
                panel.openPrivateDraft()
                panel.closeAuxiliaryInput()
                layout(panel, if (landscape) 640 else 360, if (landscape) 320 else 680)
                assertUncreated()
            } finally {
                panel.release()
            }
            assertUncreated()
        }
    }

    @Test fun explicitOpenReusesStegoViewsUntilInputViewRelease() = instrumentation.runOnMainSync {
        val panel = ZeroInputView(styledContext(night = false, landscape = false))
        try {
            panel.openTextStego()
            val form = panel.existingTextStegoPanel
            val draft = panel.existingTextStegoDraft
            assertNotNull(form)
            assertNotNull(draft)
            panel.returnToKeyboard()
            assertSame(form, panel.existingTextStegoPanel)
            assertSame(draft, panel.existingTextStegoDraft)
            panel.openTextStego()
            assertSame(form, panel.existingTextStegoPanel)
            assertSame(draft, panel.existingTextStegoDraft)
            panel.release()
            assertNull(panel.existingTextStegoPanel)
            assertNull(panel.existingTextStegoDraft)
            assertNull(form?.parent)
            assertNull(draft?.parent)
            panel.openTextStego()
            assertNull(panel.existingTextStegoPanel)
        } finally {
            panel.release()
        }
    }

    @Test fun privateCandidatesSitImmediatelyAboveTheKeysInPortrait() = instrumentation.runOnMainSync {
        val panel = ZeroInputView(ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_ZeroInput_InputMethod))
        try {
            panel.openPrivateDraft()
            panel.renderPrivateDraft("••••", true, InputSessionState(snapshot = snapshot), busy = false, showFull = false)
            layout(panel, 360, 680)
            var selected: Pair<Int, String>? = null
            panel.onCandidateSelected = { index, id -> selected = index to id }
            assertCandidateAboveKeys(panel).performClick()
            assertEquals(0 to "sample", selected)
            val previous = keyBounds(panel)
            panel.renderPrivateDraft("••••", true, InputSessionState(), busy = false, showFull = false)
            layout(panel, 360, 680)
            assertEquals(previous, keyBounds(panel))
        } finally {
            panel.release()
        }
    }

    @Test fun stegoFieldFollowsTheKeysWhenSwitchedInCompactLandscape() = instrumentation.runOnMainSync {
        val panel = ZeroInputView(styledContext(night = true, landscape = true))
        try {
            panel.applyAppearance(KeyboardAppearance(workPanelDensity = WorkPanelDensity.COMPACT))
            panel.openTextStego()
            val cover = "Public cover fixture"
            val fields = mapOf(StegoField.COVER to StegoFieldUi(cover), StegoField.SECRET to StegoFieldUi("••"))
            panel.textStegoPanel.render(StegoUiState(fields = fields), null)
            panel.renderTextStegoInput(InputSessionState(snapshot = snapshot))
            layout(panel, 640, 320)
            assertDraftAboveCandidates(panel, assertCandidateAboveKeys(panel), cover)
            val previous = keyBounds(panel)
            panel.textStegoPanel.render(StegoUiState(field = StegoField.SECRET, fields = fields), null)
            layout(panel, 640, 320)
            val body = assertDraftAboveCandidates(panel, assertCandidateAboveKeys(panel), "••")
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, body.importantForAccessibility)
            assertEquals(previous, keyBounds(panel))
        } finally {
            panel.release()
        }
    }

    @Test fun compactStegoCanExpandItsFormAndCollapseWithoutMovingTheCandidateRowAway() = instrumentation.runOnMainSync {
        val panel = ZeroInputView(styledContext(night = false, landscape = false))
        try {
            panel.openTextStego()
            panel.textStegoPanel.render(StegoUiState(), null)
            panel.renderTextStegoInput(InputSessionState(snapshot = snapshot))
            layout(panel, 360, 760)
            val standard = panel.height
            panel.applyAppearance(KeyboardAppearance(workPanelDensity = WorkPanelDensity.COMPACT))
            layout(panel, 360, 760)
            val compact = panel.height
            assertTrue(compact < standard)
            visible(panel).first { it.contentDescription == panel.context.getString(UiR.string.panel_expand) }.performClick()
            layout(panel, 360, 760)
            assertTrue(panel.height > compact)
            assertCandidateAboveKeys(panel)
            visible(panel).first { it.contentDescription == panel.context.getString(UiR.string.panel_collapse) }.performClick()
            layout(panel, 360, 760)
            assertEquals(compact, panel.height)
        } finally {
            panel.release()
        }
    }

    @Test fun aiDraftAndCandidatesStayTogetherOnSmallScreensAndUseTheAiRoute() = instrumentation.runOnMainSync {
        for (landscape in listOf(false, true)) {
            val context = styledContext(night = landscape, landscape = landscape)
            val panel = ZeroInputView(context)
            try {
                panel.renderSession(InputSessionState(privacy = SessionPrivacy(false, true, true, PrivacyReason.NONE)))
                visible(panel).first { it.contentDescription == context.getString(UiR.string.ai_open) }.performClick()
                panel.renderAiDraft("Public AI draft", InputSessionState(snapshot = snapshot))
                val width = if (landscape) 640 else 320
                val height = if (landscape) 320 else 590
                var aiSelection: Pair<Int, String>? = null
                panel.onAiCandidateSelected = { index, id -> aiSelection = index to id }
                panel.onCandidateSelected = { _, _ -> error("Draft choice reached the editor candidate handler") }
                for (density in WorkPanelDensity.entries) {
                    panel.applyAppearance(KeyboardAppearance(workPanelDensity = density))
                    layout(panel, width, height)
                    val candidate = assertCandidateAboveKeys(panel)
                    assertDraftAboveCandidates(panel, candidate, "Public AI draft")
                    candidate.performClick()
                    assertEquals(0 to "sample", aiSelection)
                }
                visible(panel).first { it.contentDescription == context.getString(UiR.string.expand_candidates) }.performClick()
                layout(panel, width, height)
                assertTrue(visible(panel).none { it is KeyboardPanel })
                assertTrue(panel.navigateBack())
                layout(panel, width, height)
                assertCandidateAboveKeys(panel)
            } finally {
                panel.release()
            }
        }
    }

    private fun styledContext(night: Boolean, landscape: Boolean): Context {
        val target = instrumentation.targetContext
        val config = Configuration(target.resources.configuration).apply {
            fontScale = 1.3f
            orientation = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        return ContextThemeWrapper(target.createConfigurationContext(config), R.style.Theme_ZeroInput_InputMethod)
    }

    private fun assertDraftAboveCandidates(panel: ZeroInputView, candidate: TextView, draft: String): TextView {
        val view = visible(panel).filterIsInstance<TextView>().single { it.text.toString() == draft }
        val draftBounds = bounds(panel, view)
        val keys = keyBounds(panel)
        assertTrue(draftBounds.top < bounds(panel, candidate).top)
        assertTrue(draftBounds.left >= keys.left && draftBounds.right <= keys.right)
        return view
    }

    private fun assertCandidateAboveKeys(panel: ZeroInputView): TextView {
        val candidate = visible(panel).filterIsInstance<TextView>().single { it.text == "你好" }
        val candidateBounds = bounds(panel, candidate)
        val keyBounds = keyBounds(panel)
        assertEquals("Candidate and key row must touch", keyBounds.top, candidateBounds.bottom)
        assertTrue(candidateBounds.left >= keyBounds.left && candidateBounds.right <= keyBounds.right)
        assertTrue(candidateBounds.height() >= dp(panel.context, 48))
        assertTrue(keyBounds.bottom <= panel.height)
        val workbench = visible(panel).firstOrNull {
            it is dev.zeroinput.ime.ui.AiWorkbenchPanelView || it is dev.zeroinput.ime.ui.StegoPanelView
        }
        if (workbench != null) {
            val functionBounds = bounds(panel, workbench)
            if (functionBounds.right <= keyBounds.left) {
                assertTrue("Side-by-side panels need a gutter",
                    keyBounds.left - functionBounds.right >= dp(panel.context, 4))
            } else {
                assertTrue(functionBounds.bottom < candidateBounds.top)
            }
        }
        return candidate
    }

    private fun keyBounds(panel: ZeroInputView) = bounds(panel, visible(panel).filterIsInstance<KeyboardPanel>().single())

    private fun layout(view: View, width: Int, height: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(dp(view.context, width), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(view.context, height), View.MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun bounds(panel: ViewGroup, view: View): Rect = Rect(0, 0, view.width, view.height).apply {
        panel.offsetDescendantRectToMyCoords(view, this)
    }

    private fun visible(view: View): List<View> = if (view.visibility != View.VISIBLE) emptyList() else {
        listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { visible(view.getChildAt(it)) } else emptyList()
    }

    private fun dp(context: Context, value: Int): Int = (value * context.resources.displayMetrics.density).toInt()
}
