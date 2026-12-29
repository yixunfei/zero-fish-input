package dev.zeroinput.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.core.privacy.PrivacyReason
import dev.zeroinput.ime.core.privacy.SessionPrivacy
import dev.zeroinput.ime.ui.KeyboardAppearance
import dev.zeroinput.ime.ui.KeyboardPanel
import dev.zeroinput.ime.ui.CipherAction
import dev.zeroinput.ime.ui.CipherFormat
import dev.zeroinput.ime.ui.CipherUiState
import dev.zeroinput.ime.ui.StegoField
import dev.zeroinput.ime.ui.StegoFieldUi
import dev.zeroinput.ime.ui.StegoUiState
import dev.zeroinput.ime.ui.WorkPanelDensity
import dev.zeroinput.ime.ui.ZeroInputView
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
class WorkPanelLayoutTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val snapshot = EngineSnapshot("nihao", "nihao", listOf(Candidate("sample", "你好")))

    @Test fun directCipherChoicesAndSubmissionStayReachableAboveTheKeys() = instrumentation.runOnMainSync {
        for (landscape in listOf(false, true)) for (night in listOf(false, true)) {
            val context = styledContext(night, landscape, if (night) Locale.SIMPLIFIED_CHINESE else Locale.US)
            val panel = ZeroInputView(context)
            try {
                panel.renderSession(InputSessionState(privacy = SessionPrivacy(false, true, true, PrivacyReason.NONE)))
                panel.openCipher()
                val form = panel.cipherPanel
                for (density in WorkPanelDensity.entries) {
                    panel.applyAppearance(KeyboardAppearance(workPanelDensity = density))
                    form.render(CipherUiState(format = CipherFormat.JWE, body = StegoFieldUi("•••")))
                    panel.renderTextStegoInput(InputSessionState(snapshot = snapshot))
                    layout(panel, if (landscape) 640 else 320, if (landscape) 320 else 590)
                    assertCandidateAboveKeys(panel)
                    val keys = keyBounds(panel)
                    val scroll = form.descendants.filterIsInstance<ScrollView>().first()
                    assertTrue(scroll.height >= dp(context, 48))
                    val actions = listOf(UiR.string.cipher_enhanced, UiR.string.cipher_jwe,
                        UiR.string.cipher_xianyu, UiR.string.cipher_run)
                    val controls = visible(panel).filterIsInstance<TextView>()
                    for (id in actions) {
                        val control = controls.single { it.text.toString() == context.getString(id) }
                        val rect = bounds(panel, control)
                        assertTrue(Rect(0, 0, panel.width, panel.height).contains(rect))
                        assertTrue(rect.width() >= dp(context, 48) && rect.height() >= dp(context, 48))
                        assertTrue(!Rect.intersects(rect, keys))
                        assertTrue(control.isEnabled)
                    }
                    assertTrue(controls.any { it.text.toString() == context.getString(UiR.string.cipher_warning) })
                }
            } finally { panel.release() }
        }
    }

    @Test fun cipherPasteBelongsToTheMessageAndOnlyResultsOfferSecureSave() = instrumentation.runOnMainSync {
        for (landscape in listOf(false, true)) for (night in listOf(false, true)) {
            val context = styledContext(night, landscape, if (night) Locale.SIMPLIFIED_CHINESE else Locale.US)
            val panel = ZeroInputView(context)
            try {
                panel.renderSession(InputSessionState(privacy = SessionPrivacy(false, true, true, PrivacyReason.NONE)))
                panel.openCipher()
                val form = panel.cipherPanel
                val actions = mutableListOf<CipherAction>()
                form.onAction = { actions.add(it) }
                fun show(state: CipherUiState) {
                    form.render(state)
                    panel.renderTextStegoInput(null, readOnly = state.result)
                    layout(panel, if (landscape) 640 else 240, if (landscape) 320 else 590)
                }
                fun find(label: Int) = visible(form).filterIsInstance<TextView>().singleOrNull {
                    it.text.toString() == context.getString(label)
                }
                fun checkCommand(control: TextView) {
                    val area = bounds(panel, control)
                    assertTrue(bounds(panel, form).contains(area))
                    assertTrue(area.width() >= dp(context, 48) && area.height() >= dp(context, 48))
                    assertTrue(control.isEnabled && control.isClickable && control.filterTouchesWhenObscured)
                    val lines = checkNotNull(control.layout)
                    assertTrue((0 until lines.lineCount).all { lines.getEllipsisCount(it) == 0 })
                }
                for (decrypt in listOf(false, true)) {
                    val state = CipherUiState(decrypt = decrypt, field = StegoField.CREDENTIAL)
                    show(state)
                    val paste = checkNotNull(find(UiR.string.cipher_paste))
                    checkCommand(paste)
                    assertEquals(context.getString(if (decrypt) UiR.string.cipher_paste_ciphertext
                        else UiR.string.cipher_paste_text), paste.contentDescription)
                    val label = checkNotNull(find(if (decrypt) UiR.string.cipher_carrier else UiR.string.cipher_body))
                    assertEquals(bounds(panel, label).top, bounds(panel, paste).top)
                    assertTrue(bounds(panel, label).right <= bounds(panel, paste).left)
                    assertTrue(find(UiR.string.cipher_save) == null)
                    paste.isPressed = true
                    show(state.copy(busy = true))
                    assertTrue(!paste.isPressed && !paste.isEnabled)
                    paste.performClick()
                }
                val result = CipherUiState(decrypt = true, result = true, body = StegoFieldUi("•••"))
                show(result)
                assertTrue(find(UiR.string.cipher_paste) == null && find(UiR.string.cipher_view) == null)
                val save = checkNotNull(find(UiR.string.cipher_save))
                checkCommand(save)
                save.isPressed = true
                form.clear()
                assertTrue(!save.isPressed && !save.isEnabled)
                save.performClick()
                assertTrue(actions.isEmpty())
            } finally { panel.release() }
        }
    }

    @Test fun stegoStartsWithConsecutiveFullSizeInputsBeforeOptionalCommands() = instrumentation.runOnMainSync {
        for (night in listOf(false, true)) {
            val context = styledContext(night, landscape = false, locale = if (night) Locale.SIMPLIFIED_CHINESE else Locale.US)
            val panel = ZeroInputView(context)
            try {
                panel.openTextStego()
                val form = panel.textStegoPanel
                val carrier = context.getString(R.string.stego_dense)
                val credential = context.getString(R.string.stego_passphrase)
                form.render(StegoUiState(canInsert = true, carrierChoice = carrier, credentialMode = credential), null)
                panel.renderTextStegoInput(InputSessionState())
                val viewport = form.descendants.filterIsInstance<ScrollView>().first()
                for (density in WorkPanelDensity.entries) {
                    panel.applyAppearance(KeyboardAppearance(workPanelDensity = density))
                    layout(panel, 320, 760)
                    val inputs = listOf(UiR.string.stego_cover_hint, UiR.string.stego_secret_hint,
                        UiR.string.stego_credential_hint).map { hint ->
                        visible(form).filterIsInstance<TextView>().single { it.hint == context.getString(hint) }
                    }
                    val count = if (density == WorkPanelDensity.STANDARD) 3 else 2
                    val area = bounds(form, viewport)
                    inputs.take(count).forEach {
                        assertTrue("An entire input should fit without scrolling at $density", area.contains(bounds(form, it)))
                        assertTrue(it.height >= dp(context, 48))
                        assertTrue(it.text.isEmpty() && !it.isFocusable)
                    }
                    assertEquals(0, viewport.scrollY)
                    listOf(carrier, credential).forEach { choice ->
                        val selector = visible(panel).filterIsInstance<TextView>().single {
                            it.text == context.getString(UiR.string.stego_current_choice, choice)
                        }
                        assertTrue(bounds(panel, selector).bottom <= bounds(panel, form).top)
                        assertTrue(selector.height >= dp(context, 48))
                        val lines = checkNotNull(selector.layout)
                        assertTrue("Default choice and arrow must be readable",
                            (0 until lines.lineCount).all { lines.getEllipsisCount(it) == 0 })
                    }
                }
                panel.returnToKeyboard()
                assertTrue(panel.descendants.filterIsInstance<TextView>().none {
                    it.contentDescription == context.getString(UiR.string.stego_carrier_choice, carrier) ||
                        it.contentDescription == context.getString(UiR.string.stego_credential_choice, credential)
                })
            } finally { panel.release() }
        }
    }

    @Test fun privateCandidatesSitImmediatelyAboveTheKeysInPortrait() = instrumentation.runOnMainSync {
        val panel = ZeroInputView(ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_ZeroInput_InputMethod))
        try {
            panel.openPrivateDraft()
            panel.renderPrivateDraft("", false, InputSessionState(), busy = false, showFull = false)
            val emptyDraft = visible(panel).filterIsInstance<TextView>().single {
                it.hint == panel.context.getString(UiR.string.private_draft_hint)
            }
            assertTrue(emptyDraft.text.isEmpty())
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, emptyDraft.importantForAccessibility)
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

    @Test fun stegoFieldsStayInTheFormAndCandidatesRemainAboveTheLandscapeKeys() = instrumentation.runOnMainSync {
        val panel = ZeroInputView(styledContext(night = true, landscape = true))
        try {
            panel.applyAppearance(KeyboardAppearance(workPanelDensity = WorkPanelDensity.COMPACT))
            panel.openTextStego()
            val cover = "Public cover fixture"
            val fields = mapOf(StegoField.COVER to StegoFieldUi(cover), StegoField.SECRET to StegoFieldUi("••"))
            panel.textStegoPanel.render(StegoUiState(fields = fields), null)
            panel.renderTextStegoInput(InputSessionState(snapshot = snapshot))
            layout(panel, 640, 320)
            assertCandidateAboveKeys(panel)
            val coverBody = visible(panel.textStegoPanel).filterIsInstance<TextView>().single { it.text.toString() == cover && it.hint != null }
            val originalParent = coverBody.parent
            val previous = keyBounds(panel)
            panel.textStegoPanel.render(StegoUiState(field = StegoField.SECRET, fields = fields), null)
            layout(panel, 640, 320)
            assertCandidateAboveKeys(panel)
            assertEquals(originalParent, coverBody.parent)
            val body = visible(panel.textStegoPanel).filterIsInstance<TextView>().single { it.text.toString() == "••" && it.hint != null }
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

    private fun styledContext(night: Boolean, landscape: Boolean, locale: Locale? = null): Context {
        val target = instrumentation.targetContext
        val config = Configuration(target.resources.configuration).apply {
            if (locale != null) setLocale(locale)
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
