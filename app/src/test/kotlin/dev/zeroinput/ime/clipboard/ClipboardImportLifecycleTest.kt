package dev.zeroinput.ime.clipboard

import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.TextView
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.auth.AuthenticationBroker
import dev.zeroinput.ime.auth.SecureClipboardUnlockActivity
import dev.zeroinput.security.AuthenticationGrant
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class ClipboardImportLifecycleTest {
    @Test fun lossOfFocusDuringSaveClearsThePreviewAndReportsAnUnconfirmedResultOnce() {
        val graph = RuntimeEnvironment.getApplication().let { (it as ZeroInputApplication).graph }
        val enabled = graph.settings.secureClipboardEnabled
        graph.settings.secureClipboardEnabled = true
        val fixture = "public share fixture"
        val incoming = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, fixture)
        val controller = Robolectric.buildActivity(ClipboardImportActivity::class.java, incoming)
            .setup().windowFocusChanged(true)
        val page = controller.get()
        fun matches(value: String): List<View> = ArrayList<View>().apply {
            page.window.decorView.findViewsWithText(this, value, View.FIND_VIEWS_WITH_TEXT)
        }.filter { it is TextView && it.text.toString() == value && it.isShown }
        fun click(id: Int) = assertTrue(matches(page.getString(id)).filterIsInstance<Button>().single().performClick())
        try {
            click(R.string.clipboard_import_authenticate)
            val request = shadowOf(page).nextStartedActivity
            val id = checkNotNull(request.getStringExtra(SecureClipboardUnlockActivity.EXTRA_REQUEST_ID))
            AuthenticationBroker.complete(id, AuthenticationGrant.afterSuccessfulSystemAuthentication())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, matches(fixture).size)
            val toasts = ShadowToast.shownToastCount()
            click(R.string.save)
            controller.windowFocusChanged(false)
            assertTrue(page.isFinishing)
            assertTrue(matches(fixture).isEmpty())
            assertEquals(page.getString(R.string.import_save_unknown), ShadowToast.getTextOfLatestToast())
            assertEquals(toasts + 1, ShadowToast.shownToastCount())
        } finally {
            controller.pause().stop().destroy()
            graph.settings.secureClipboardEnabled = enabled
        }
    }
}
