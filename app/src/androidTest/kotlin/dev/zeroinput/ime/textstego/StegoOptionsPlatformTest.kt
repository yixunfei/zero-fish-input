package dev.zeroinput.ime.textstego

import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.CheckBox
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.R as AppR
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.core.stego.StegoCarrierCodec
import dev.zeroinput.ime.core.stego.StegoTransport
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.ui.*
import dev.zeroinput.security.message.MessageCredential
import dev.zeroinput.security.message.MessageCredentialMode
import dev.zeroinput.security.message.MessageEnvelope
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StegoOptionsPlatformTest {
    @Test fun switchingAwayFromBitCountViaEitherMenuRoutesTheFirstKeyToThePassphrase() = withKeyboard { workspace, view ->
        val panel = view.textStegoPanel
        for (advanced in listOf(true, false)) {
            Device.onMain { panel.onAction(StegoAction.CREDENTIAL_MODE) }
            Device.click(Device.context.getString(AppR.string.stego_random_key))
            Device.instrumentation.waitForIdleSync()
            Device.onMain {
                panel.onAction(StegoAction.KEY_BITS)
                panel.onAction(if (advanced) StegoAction.OPTIONS else StegoAction.CREDENTIAL_MODE)
            }
            if (advanced) Device.click(Device.context.getString(AppR.string.stego_credential_mode))
            Device.click(Device.context.getString(AppR.string.stego_passphrase))
            Device.instrumentation.waitForIdleSync()
            Device.onMain {
                workspace.type(KeyboardAction.Text("q"))
                panel.onAction(StegoAction.REVEAL)
                val credential = nodes(panel).filterIsInstance<TextView>().single {
                    it.hint?.toString() == it.context.getString(R.string.stego_credential_hint)
                }
                assertTrue(credential.isShown && credential.text.toString() == "q")
            }
        }
    }

    @Test fun confirmedNoteOpensWithTheCarrierOnlyWhenDecryptingAndCancelNeverOpensIt() {
        val cover = "public cover"
        val operation = Mac.getInstance("HmacSHA256").apply {
            init(KeyGenerator.getInstance("HmacSHA256").generateKey())
        }
        val envelope = MessageCredential(MessageCredentialMode.LOCAL_BIOMETRIC_PASSWORD,
            "fixture passphrase".toCharArray(), localOperation = operation).use {
            MessageEnvelope().seal(cover.toCharArray(), "sample".toCharArray(), it)
        }
        val received = try { StegoCarrierCodec.encode(cover, envelope, StegoTransport.VISIBLE_BASE64) }
            finally { envelope.fill(0) }
        var launches = 0
        var decrypting = true
        withKeyboard(openNote = { carrier ->
            try {
                launches++
                assertTrue(if (decrypting) carrier != null && received.contentEquals(String(carrier)) else carrier == null)
            } finally { carrier?.fill('\u0000') }
        }) { workspace, view ->
            Device.onMain {
                view.textStegoPanel.onAction(StegoAction.DECRYPT)
                assertTrue(workspace.importCarrier(received))
                assertTrue(workspace.localNoteSelected)
            }
            for (direction in listOf(true, false)) {
                decrypting = direction
                if (!direction) Device.onMain { view.textStegoPanel.onAction(StegoAction.ENCRYPT) }
                val before = launches
                for (confirm in listOf(false, true)) {
                    Device.onMain { view.textStegoPanel.onAction(StegoAction.PREPARE) }
                    respondToNotePrompt(view, confirm)
                    Device.instrumentation.waitForIdleSync()
                    assertEquals(if (confirm) before + 1 else before, launches)
                }
            }
        }
    }

    private fun respondToNotePrompt(view: View, confirm: Boolean) {
        if (Build.VERSION.SDK_INT < 29) {
            Device.click(view.context.getString(if (confirm) android.R.string.ok else android.R.string.cancel))
            return
        }
        Device.instrumentation.waitForIdleSync()
        Device.onMain {
            // Match the note warning itself. The platform may transform the case of action labels.
            val warning = view.context.getString(AppR.string.stego_local_move)
            val dialog = WindowInspector.getGlobalWindowViews().single { window ->
                window.findViewById<TextView>(android.R.id.message)?.text?.toString() == warning
            }
            val button = requireNotNull(dialog.findViewById<View>(if (confirm) android.R.id.button1 else android.R.id.button2))
            assertTrue(button.isShown && button.isEnabled && button.performClick())
        }
    }

    private fun withKeyboard(openNote: (CharArray?) -> Unit = { fail() }, test: (StegoWorkspace, ZeroInputView) -> Unit) {
        ActivityScenario.launch<KeyboardPreviewFixtureActivity>(Intent(Device.context, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            lateinit var view: ZeroInputView
            lateinit var workspace: StegoWorkspace
            scenario.onActivity { activity ->
                val graph = (Device.context.applicationContext as ZeroInputApplication).graph
                view = activity.keyboard
                workspace = StegoWorkspace({ graph }, Handler(Looper.getMainLooper()), view, { true }, { null },
                    {}, {}, {}, openLocalNote = openNote)
                view.openTextStego()
                workspace.open(InputLanguage.ENGLISH, ChineseInputOptions())
            }
            try { test(workspace, view) } finally { scenario.onActivity { workspace.close(); view.release() } }
        }
    }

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
