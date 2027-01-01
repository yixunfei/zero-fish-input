package dev.zeroinput.ime.textstego

import android.content.Intent
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.descendants
import dev.zeroinput.ime.clipboard.ClipboardImportActivity
import dev.zeroinput.ime.clipboard.ClipboardImportView
import dev.zeroinput.ime.core.stego.StegoCarrierCodec
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.R as UiR
import dev.zeroinput.ime.ui.StegoAction
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.security.message.MessageCredentialMode
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StegoSharedFileReturnTest {
    @Test fun sharedCarrierReturnsToAnEmptyReceiveOnlyWorkspace() = checkReturn(Intent.ACTION_SEND, null)

    @Test fun selectedCarrierReturnsToAnEmptyReceiveOnlyWorkspace() = checkReturn(Intent.ACTION_PROCESS_TEXT, null)

    @Test fun sharedWordingReturnsToAnEmptyReceiveOnlyWorkspace() = checkReturn(Intent.ACTION_SEND, wording)

    @Test fun selectedWordingReturnsToAnEmptyReceiveOnlyWorkspace() = checkReturn(Intent.ACTION_PROCESS_TEXT, wording)

    private val wording = StegoWordingFile(StegoWordingProfile.VERSE, true, MessageCredentialMode.KEY_FILE)

    private fun checkReturn(action: String, fileUse: StegoWordingFile?) {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val intent = openSharedSource(action)
        val controller = Robolectric.buildActivity(StegoSourceActivity::class.java, intent)
            .setup().windowFocusChanged(true)
        val host = controller.get()
        try {
            // Simulate file delivery after the first page has consumed and cleared the shared text.
            val page = host.javaClass
            page.getDeclaredField("fileUse").apply { isAccessible = true }.set(host, fileUse)
            page.getDeclaredMethod("launchWorkspace", ByteArray::class.java)
                .apply { isAccessible = true }.invoke(host, ByteArray(32))
            val keyboard = (host.window.decorView as ViewGroup).descendants.filterIsInstance<ZeroInputView>().single()
            val panel = keyboard.textStegoPanel
            val labels = panel.descendants.filterIsInstance<TextView>()
            panel.onAction(StegoAction.ENCRYPT)
            assertTrue(labels.single { it.text.toString() == host.getString(UiR.string.stego_decrypt) }.isSelected)
            assertFalse(labels.single { it.text.toString() == host.getString(UiR.string.stego_encrypt) }.isShown)
            val carrier = labels.single { it.hint?.toString() == host.getString(UiR.string.stego_carrier_hint) }
            assertTrue(carrier.isShown && carrier.text.isEmpty())
            keyboard.dispatchKeyboardAction(KeyboardAction.LiteralText("!"))
            assertTrue(carrier.text.toString() == "!")
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun openSharedSource(action: String): Intent {
        val extra = if (action == Intent.ACTION_SEND) Intent.EXTRA_TEXT else Intent.EXTRA_PROCESS_TEXT
        val incoming = Intent(action).setType("text/plain").putExtra(extra, StegoCarrierCodec.ciphertext(ByteArray(162)))
        val controller = Robolectric.buildActivity(ClipboardImportActivity::class.java, incoming)
            .setup().windowFocusChanged(true)
        val page = controller.get()
        return try {
            (page.window.decorView as ViewGroup).descendants.filterIsInstance<ClipboardImportView>().single().onStegoAction()
            requireNotNull(shadowOf(page).nextStartedActivity)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
