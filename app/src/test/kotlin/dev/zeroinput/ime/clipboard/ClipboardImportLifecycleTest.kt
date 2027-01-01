package dev.zeroinput.ime.clipboard

import android.content.Intent
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.core.view.descendants
import com.google.android.material.textfield.TextInputLayout
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.auth.AuthenticationBroker
import dev.zeroinput.ime.auth.SecureClipboardUnlockActivity
import dev.zeroinput.security.AuthenticationGrant
import dev.zeroinput.userdata.SecureClipboardVault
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
    @Test fun theImportLabelRejectsOversizedEditsWithoutLosingTheSelectionOrSplittingAnEmoji() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ZeroInput)
        val view = ClipboardImportView(context)
        view.showAuthorized("public fixture")
        val field = view.descendants.filterIsInstance<TextInputLayout>().single()
        val editor = checkNotNull(field.editText)
        val editable = checkNotNull(editor.text)
        val limit = SecureClipboardVault.MAX_LABEL_LENGTH
        val warning = context.getString(R.string.secure_clipboard_edit_too_long, limit)

        editable.append("a".repeat(limit + 1))
        assertTrue(view.label().isEmpty())
        assertEquals(warning, field.error?.toString())
        val original = "a".repeat(limit)
        editable.append(original)
        assertNull(field.error)
        assertTrue(original == view.label())

        editor.setSelection(1, 3)
        editable.replace(1, 3, "xyz")
        assertTrue(original == view.label())
        assertEquals(warning, field.error?.toString())
        assertEquals(1, editor.selectionStart)
        assertEquals(3, editor.selectionEnd)
        editable.replace(1, 3, "x😀")
        assertTrue(original == view.label())
        assertEquals(warning, field.error?.toString())
        editable.replace(1, 3, "😀")
        assertTrue(view.label() == original.replaceRange(1, 3, "😀"))
        assertNull(field.error)
        view.clearText()
        assertTrue(view.label().isEmpty())
    }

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
