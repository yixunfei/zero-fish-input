package dev.zeroinput.ime.settings

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.os.Looper
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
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
    @Test fun leavingTheHostDismissesBothAboutStepsAndRetiresQueuedActions() {
        for (links in listOf(false, true)) {
            val owner = Robolectric.buildActivity(Activity::class.java).setup()
            val activity = owner.get().apply { setTheme(R.style.Theme_ZeroInput) }
            showAboutDialog(activity)
            val about = ShadowDialog.getLatestDialog() as AlertDialog
            val openLinks = about.getButton(DialogInterface.BUTTON_POSITIVE)
            if (links) {
                openLinks.performClick()
                shadowOf(Looper.getMainLooper()).idle()
            }
            val shown = ShadowDialog.getLatestDialog() as AlertDialog
            assertTrue(shown.isShowing)
            owner.pause().stop().destroy()
            if (links) shown.listView.performItemClick(null, 0, shown.listView.adapter.getItemId(0))
            else openLinks.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(shown.isShowing)
            assertFalse(ShadowDialog.getLatestDialog().isShowing)
            assertNull(shadowOf(activity).nextStartedActivity)
        }
    }

    @Test @Config(application = ZeroInputApplication::class)
    fun foregroundImportMustBeConfirmedAgainAfterLeavingSettings() {
        val owner = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = owner.get()
        val graph = (activity.application as ZeroInputApplication).graph
        val screen = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as SettingsScreenView
        try {
            graph.settings.secureClipboardEnabled = true
            screen.onImportChanged(true)
            val previous = ShadowDialog.getLatestDialog() as AlertDialog
            val oldAction = previous.getButton(DialogInterface.BUTTON_POSITIVE)
            assertTrue(previous.isShowing)
            owner.pause()
            assertFalse(previous.isShowing)
            owner.resume()
            screen.onImportChanged(true)
            val fresh = ShadowDialog.getLatestDialog() as AlertDialog
            assertTrue(fresh.isShowing)
            oldAction.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(graph.clipboardGuardPreferences.options.foregroundImport)
            val prefs = graph.clipboardGuardPreferences
            val reviewed = prefs.options
            prefs.options = reviewed.copy(overlaySeconds = 10)
            prefs.options = reviewed
            fresh.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(prefs.options.foregroundImport)
            screen.onImportChanged(true)
            (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(graph.clipboardGuardPreferences.options.foregroundImport)
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun publicFeedbackUsesTheIssuePage() = checkDestination(R.string.trust_feedback, "issues")

    @Test fun securityReportsUseThePrivateChannel() =
        checkDestination(R.string.trust_private_report, "security/advisories/new")

    private fun checkDestination(label: Int, path: String) {
        val owner = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = owner.get().apply { setTheme(R.style.Theme_ZeroInput) }
            showAboutDialog(activity)
            val about = ShadowDialog.getLatestDialog() as AlertDialog
            assertNull(shadowOf(activity).nextStartedActivity)
            about.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val list = (ShadowDialog.getLatestDialog() as AlertDialog).listView
            val choice = (0 until list.count).single { list.getItemAtPosition(it) == activity.getString(label) }
            list.performItemClick(null, choice, list.adapter.getItemId(choice))
            val intent = checkNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals("https://github.com/yixunfei/zero-fish-input/$path", intent.dataString)
            assertNull(intent.extras)
        } finally { owner.pause().stop().destroy() }
    }
}
