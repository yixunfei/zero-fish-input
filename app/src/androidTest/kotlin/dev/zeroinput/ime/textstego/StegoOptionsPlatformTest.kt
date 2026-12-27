package dev.zeroinput.ime.textstego

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.ui.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StegoOptionsPlatformTest {
    @Test fun dismissingOrFailingToShowAVaultChoiceCancelsItButSelectingDoesNot() {
        ActivityScenario.launch<KeyboardPreviewFixtureActivity>(Intent(Device.context, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            var valid = true
            var cancellations = 0
            var selections = 0
            lateinit var chooser: StegoOptionsDialog
            fun open() = chooser.choose(R.string.stego_vault, listOf("Public entry"),
                onAbandoned = { cancellations++ }) { selections++ }
            scenario.onActivity {
                // Like the vault picker, use an Activity window, not the preview's configuration context.
                chooser = StegoOptionsDialog(it.window.decorView, { valid }).apply { attachToIme = false }
                open()
            }
            Device.await { Device.findText("Public entry") != null }
            Device.instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            Device.await { Device.findText("Public entry") == null }
            Device.instrumentation.waitForIdleSync()
            scenario.onActivity { assertEquals(1, cancellations) }
            scenario.onActivity { open() }
            Device.click("Public entry")
            Device.instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertEquals(1, selections)
                assertEquals(1, cancellations)
                valid = false
                open()
                assertEquals(2, cancellations)
                chooser.close()
            }
        }
    }

    @Test fun inlineCheckboxesKeepSelectionOrderAndRevokedCallbacksCannotMutateOptions() {
        ActivityScenario.launch<KeyboardPreviewFixtureActivity>(Intent(Device.context, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            scenario.onActivity { activity ->
                val graph = (Device.context.applicationContext as ZeroInputApplication).graph
                var active = true
                val view = activity.keyboard
                val workspace = StegoWorkspace({ graph }, Handler(Looper.getMainLooper()), view, { active }, { null }, {}, {}, {})
                try {
                    view.openTextStego(); workspace.open(InputLanguage.ENGLISH, ChineseInputOptions())
                    val algorithms = nodes(view.textStegoPanel).filterIsInstance<StegoAlgorithmView>().single()
                    val checks = nodes(algorithms).filterIsInstance<CheckBox>()
                    assertEquals(6, checks.size)
                    val aes = checks.single { "AES" in it.text }
                    val sm4 = checks.single { "SM4" in it.text }
                    val chacha = checks.single { "XChaCha20" in it.text }
                    assertTrue(aes.isChecked)
                    aes.performClick(); sm4.performClick(); chacha.performClick(); aes.performClick()
                    assertEquals("1. SM4-GCM", sm4.text.toString())
                    assertEquals("2. XChaCha20-Poly1305", chacha.text.toString())
                    assertEquals("3. AES-GCM", aes.text.toString())
                    val earlier = nodes(view.textStegoPanel).single {
                        it.contentDescription?.toString() == activity.getString(dev.zeroinput.ime.ui.R.string.stego_earlier_for, "AES-GCM")
                    }
                    earlier.performClick()
                    assertEquals("2. AES-GCM", aes.text.toString())
                    val stale = view.textStegoPanel.onSelectAlgorithm
                    active = false
                    stale(1, false)
                    assertEquals("2. AES-GCM", aes.text.toString())
                    active = true
                    workspace.close(); workspace.open(InputLanguage.ENGLISH, ChineseInputOptions())
                    stale(1, false)
                    assertTrue(aes.isChecked)
                } finally { workspace.close(); view.release() }
            }
        }
    }

    private fun nodes(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { nodes(view.getChildAt(it)) } else emptyList()
}
