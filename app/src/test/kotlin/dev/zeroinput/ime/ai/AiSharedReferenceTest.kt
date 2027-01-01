package dev.zeroinput.ime.ai

import android.content.Intent
import android.view.View
import android.widget.Button
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.clipboard.ClipboardImportActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class AiSharedReferenceTest {
    @Test fun sharedTextWithAFormFeedCannotReplaceReviewedContentOrReportReady() {
        val incoming = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "a\u000Cb")
        val page = Robolectric.buildActivity(ClipboardImportActivity::class.java, incoming)
            .setup().windowFocusChanged(true)
        val activity = page.get()
        val inbox = (activity.application as ZeroInputApplication).graph.aiContentInbox
        try {
            val previous = AiImportedContent("fixture".toCharArray(), emptyList())
            inbox.put(previous)
            val buttons = ArrayList<View>()
            val action = activity.getString(R.string.clipboard_import_ai)
            activity.window.decorView.findViewsWithText(buttons, action, View.FIND_VIEWS_WITH_TEXT)
            buttons.filterIsInstance<Button>().single { it.isShown && it.text.toString() == action }.performClick()
            assertFalse(activity.isFinishing)
            assertEquals(activity.getString(R.string.ai_import_invalid_text), ShadowToast.getTextOfLatestToast())
            checkNotNull(inbox.take()).use { assertSame(previous, it) }
        } finally {
            inbox.clear()
            page.pause().stop().destroy()
        }
    }
}
