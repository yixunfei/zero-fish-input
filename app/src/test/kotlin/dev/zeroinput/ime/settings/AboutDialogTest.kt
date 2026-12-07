package dev.zeroinput.ime.settings

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import dev.zeroinput.ime.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AboutDialogTest {
    @Test fun openingAboutIsOfflineAndFeedbackOpensOnlyThePublicIssuePage() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = owner.get().apply { setTheme(R.style.Theme_ZeroInput) }
            showAboutDialog(activity)
            val about = ShadowDialog.getLatestDialog() as AlertDialog
            assertNull(shadowOf(activity).nextStartedActivity)
            about.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val list = (ShadowDialog.getLatestDialog() as AlertDialog).listView
            val choice = (0 until list.count).single { list.getItemAtPosition(it) == activity.getString(R.string.trust_feedback) }
            list.performItemClick(null, choice, list.adapter.getItemId(choice))
            val intent = checkNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals("https://github.com/yixunfei/zero-fish-input/issues", intent.dataString)
            assertNull(intent.extras)
        } finally { owner.pause().stop().destroy() }
    }
}
