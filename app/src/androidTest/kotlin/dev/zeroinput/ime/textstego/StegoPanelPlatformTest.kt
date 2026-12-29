package dev.zeroinput.ime.textstego

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.core.privacy.PrivacyReason
import dev.zeroinput.ime.core.privacy.SessionPrivacy
import dev.zeroinput.ime.settings.KeyboardThemeContext
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.ui.InputEngineStatus
import dev.zeroinput.ime.ui.KeyboardTheme
import dev.zeroinput.ime.ui.R as UiR
import dev.zeroinput.ime.ui.StegoAction
import dev.zeroinput.ime.ui.StegoUiState
import dev.zeroinput.ime.ui.ZeroInputView
import com.google.android.material.button.MaterialButton
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StegoPanelPlatformTest {
    @Test fun revealedPlaintextScrollsThroughItsLastLineAndHidingRemovesIt() {
        ActivityScenario.launch<KeyboardPreviewFixtureActivity>(Intent(Device.context, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            scenario.onActivity { activity ->
                val keyboard = activity.keyboard
                try {
                    keyboard.openTextStego()
                    val panel = keyboard.textStegoPanel
                    val lines = (1..6).joinToString("\n") { "line $it" }
                    val state = StegoUiState(decrypt = true, hasResult = true, revealed = true, text = lines)
                    panel.render(state, null)
                    fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec(
                        (dp * panel.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY)
                    panel.measure(exact(320), exact(220))
                    panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
                    val output = nodes(panel).filterIsInstance<TextView>().single { it.text.toString() == lines }
                    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, output.importantForAccessibility)
                    val layout = requireNotNull(output.layout)
                    assertEquals(6, layout.lineCount)
                    val last = Rect(0, output.totalPaddingTop + layout.getLineTop(5),
                        output.width, output.totalPaddingTop + layout.getLineBottom(5))
                    assertTrue(last.bottom <= output.height)
                    val viewport = nodes(panel).filterIsInstance<ScrollView>().single()
                    viewport.offsetDescendantRectToMyCoords(output, last)
                    viewport.scrollTo(0, last.bottom - viewport.height)
                    assertTrue(viewport.scrollY > 0)
                    assertTrue(viewport.scrollY <= last.top && viewport.scrollY + viewport.height >= last.bottom)
                    panel.render(state.copy(revealed = false, text = "••••"), null)
                    assertEquals(4, output.maxLines)
                    assertFalse(nodes(panel).filterIsInstance<TextView>().any { lines in it.text })
                } finally { keyboard.release() }
            }
        }
    }

    @Test fun privateNoteCanReturnToEncryptionWhileSharedMessagesStayReceiveOnly() {
        ActivityScenario.launch<KeyboardPreviewFixtureActivity>(Intent(Device.context, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            scenario.onActivity { activity ->
                val graph = (Device.context.applicationContext as ZeroInputApplication).graph
                val view = activity.keyboard
                val workspace = StegoWorkspace({ graph }, Handler(Looper.getMainLooper()), view, { true },
                    { error("No external editor") }, {}, {}, {}, isKeyboard = false)
                fun button(label: Int) = nodes(view.textStegoPanel).filterIsInstance<MaterialButton>()
                    .single { it.text == view.context.getString(label) }
                try {
                    view.openTextStego()
                    workspace.open(InputLanguage.ENGLISH, ChineseInputOptions(), localNote = true)
                    val encrypt = button(UiR.string.stego_encrypt)
                    button(UiR.string.stego_decrypt).performClick()
                    assertFalse(button(UiR.string.stego_selection).isShown)
                    assertTrue(encrypt.isShown && encrypt.isEnabled)
                    encrypt.performClick()
                    assertTrue(encrypt.isSelected && workspace.localNoteSelected)
                    assertFalse(button(UiR.string.stego_encrypt_insert).isShown)
                    assertFalse(button(UiR.string.stego_insert).isShown)
                    workspace.open(InputLanguage.ENGLISH, ChineseInputOptions(), carrier = "public sample")
                    assertFalse(encrypt.isShown)
                    encrypt.performClick()
                    assertTrue(button(UiR.string.stego_decrypt).isSelected)
                } finally { workspace.close(); view.release() }
            }
        }
    }

    @Test fun toolbarKeepsStegoNextToShapeAndMoreReachableAtBothWidths() {
        ActivityScenario.launch<KeyboardPreviewFixtureActivity>(Intent(Device.context, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            scenario.onActivity { activity ->
                activity.keyboard.release()
                for ((locale, language) in listOf(Locale.SIMPLIFIED_CHINESE to InputLanguage.CHINESE,
                    Locale.ENGLISH to InputLanguage.ENGLISH)) {
                    val config = Configuration(activity.resources.configuration).apply { setLocale(locale) }
                    val themed = KeyboardThemeContext.create(activity.createConfigurationContext(config), KeyboardTheme.CLASSIC)
                    val panel = ZeroInputView(themed)
                    try {
                        activity.setContentView(panel)
                        panel.setExternalInsets(true)
                        for (width in listOf(480, 320)) checkToolbar(panel, width, language)
                    } finally { panel.release() }
                }
            }
        }
    }

    private fun checkToolbar(panel: ZeroInputView, widthDp: Int, language: InputLanguage) {
        val ready = InputSessionState(language = language, privacy = SessionPrivacy(false, true, true, PrivacyReason.NONE))
        panel.renderSession(ready)
        fun dp(value: Int) = (panel.resources.displayMetrics.density * value).toInt()
        panel.measure(View.MeasureSpec.makeMeasureSpec(dp(widthDp), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(680), View.MeasureSpec.AT_MOST))
        panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
        fun button(label: Int): TextView {
            val matches = nodes(panel).filter { it.isShown && it.contentDescription == panel.context.getString(label) }
            assertEquals("Expected one visible toolbar control for resource $label", 1, matches.size)
            val view = matches.single()
            assertTrue(view is TextView && view.isClickable && view.isEnabled)
            return requireNotNull(view as? TextView)
        }
        val shape = button(UiR.string.shape_open)
        val stego = button(UiR.string.stego_open)
        val more = button(UiR.string.keyboard_tools)
        val numbers = button(UiR.string.key_numbers)
        val row = requireNotNull(shape.parent as? ViewGroup)
        listOf(stego, more, numbers).forEach { assertSame(row, it.parent) }
        assertEquals(panel.context.getString(UiR.string.stego_short), stego.text.toString())
        assertEquals(1, stego.text.length)
        assertEquals("☰", more.text.toString())
        assertEquals(shape.right, stego.left)
        if (widthDp == 320) assertEquals(0, more.left)
        else assertTrue(stego.right <= more.left && more.right <= numbers.left)
        assertTrue(more.left >= 0 && more.right <= requireNotNull(row.parent as? View).width)
        var requests = 0
        panel.onTextStegoRequested = { requests++ }
        assertTrue(stego.performClick())
        assertEquals(1, requests)
        assertTrue(more.performClick())
        assertFalse(more.isShown)
        assertFalse(shape.isShown)
        assertTrue(panel.navigateBack())
        panel.renderSession(ready.copy(privacy = SessionPrivacy(true, false, false, PrivacyReason.PASSWORD_FIELD)))
        assertFalse(shape.isShown)
        assertFalse(stego.isShown)
        assertTrue(more.isShown)
    }

    @Test fun resultHasFourDirectSaveCommandsAndDraftNeverOffersCredentialSave() {
        ActivityScenario.launch<KeyboardPreviewFixtureActivity>(Intent(Device.context, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            scenario.onActivity { activity ->
                activity.keyboard.openTextStego()
                val panel = activity.keyboard.textStegoPanel
                try {
                    panel.render(StegoUiState(prepared = true, canInsert = true), null)
                    val actions = mutableListOf<StegoAction>()
                    panel.onAction = { actions += it }
                    val saveLabels = listOf(dev.zeroinput.ime.ui.R.string.stego_save_plaintext,
                        dev.zeroinput.ime.ui.R.string.stego_save_cover, dev.zeroinput.ime.ui.R.string.stego_save_ciphertext,
                        dev.zeroinput.ime.ui.R.string.stego_save_carrier)
                    saveLabels.forEach { label ->
                        val button = nodes(panel).filterIsInstance<MaterialButton>().single { it.text == it.context.getString(label) }
                        assertEquals(View.VISIBLE, button.visibility)
                        button.performClick()
                    }
                    assertEquals(listOf(StegoAction.SAVE, StegoAction.SAVE_COVER, StegoAction.SAVE_CIPHERTEXT,
                        StegoAction.SAVE_CARRIER), actions)
                    panel.render(StegoUiState(field = dev.zeroinput.ime.ui.StegoField.CREDENTIAL), null)
                    assertFalse(nodes(panel).filterIsInstance<MaterialButton>().any {
                        it.visibility == View.VISIBLE && it.text == it.context.getString(dev.zeroinput.ime.ui.R.string.stego_save_field)
                    })
                } finally { activity.keyboard.release() }
            }
        }
    }

    @Test fun closingSteganographyCannotExposeItsCandidatesWhenEngineStatusReappears() {
        val secret = "public secret candidate"
        ActivityScenario.launch<KeyboardPreviewFixtureActivity>(Intent(Device.context, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            scenario.onActivity { activity ->
                val panel = activity.keyboard
                try {
                    panel.renderSession(InputSessionState())
                    panel.openTextStego()
                    assertFalse(nodes(panel).filterIsInstance<TextView>().any { it.isShown && it.text.toString() == "☰" })
                    panel.renderTextStegoInput(InputSessionState(snapshot = EngineSnapshot("public-code", "public composition",
                        listOf(Candidate("public-candidate", secret)))))
                    assertTrue(nodes(panel).filterIsInstance<TextView>().any { it.isShown && secret in it.text })
                    panel.returnToKeyboard()
                    panel.renderEngineStatus(InputEngineStatus.FAILED)
                    assertFalse("Old private candidates must be cleared before the normal strip reappears",
                        nodes(panel).filterIsInstance<TextView>().any { it.isShown && secret in it.text })
                } finally { panel.release() }
            }
        }
    }

    private fun nodes(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { nodes(view.getChildAt(it)) } else emptyList()
}
