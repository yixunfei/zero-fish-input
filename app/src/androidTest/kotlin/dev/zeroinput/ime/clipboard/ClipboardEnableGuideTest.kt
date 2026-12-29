package dev.zeroinput.ime.clipboard

import android.content.Intent
import android.graphics.Rect
import android.view.View
import android.view.inspector.WindowInspector
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.auth.SecureClipboardUnlockActivity
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.settings.MainActivity
import dev.zeroinput.ime.settings.SecureClipboardManagerActivity
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ClipboardEnableGuideTest {
    private val context get() = Device.context
    private val graph get() = (context.applicationContext as ZeroInputApplication).graph

    @Test fun settingsShowSeparateGuidesForPrivateInputAndSecureClipboard() {
        assumeTrue(!graph.settings.privateDraftEnabled)
        val initial = graph.settings.secureClipboardEnabled
        Device.onMain { graph.settings.secureClipboardEnabled = false }
        val activity = Device.instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val monitor = Device.instrumentation.addMonitor(SecureClipboardUnlockActivity::class.java.name, null, false)
        try {
            Device.onMain {
                assertTrue(activity.window.decorView.findViewWithTag<View>(R.string.settings_privacy).performClick())
            }
            val next = context.getString(R.string.clipboard_guide_continue)
            Device.await { Device.findText(context.getString(R.string.settings_privacy)) != null }
            tapSetting(activity, R.string.private_draft_default)
            Device.await { Device.findText(next)?.window?.isFocused == true }
            assertTrue(Device.findText(context.getString(R.string.private_draft_guide_title))?.window?.isFocused == true)
            click(R.string.cancel)
            Device.await { activity.hasWindowFocus() }
            tapSetting(activity, R.string.secure_clipboard_enable_setting)
            Device.await { Device.findText(next)?.window?.isFocused == true }
            assertNull(Device.findText(context.getString(R.string.private_draft_guide_title)))
            assertTrue(Device.findText(next)?.window?.root
                ?.findAccessibilityNodeInfosByText(context.getString(R.string.clipboard_guide_title))?.isNotEmpty() == true)
            click(R.string.cancel)
            Device.await { activity.hasWindowFocus() }
            assertEquals(0, monitor.hits)
            assertFalse(graph.settings.privateDraftEnabled)
            assertFalse(graph.settings.secureClipboardEnabled)
        } finally {
            Device.instrumentation.removeMonitor(monitor)
            Device.onMain { activity.finish(); graph.settings.secureClipboardEnabled = initial }
        }
    }

    @Test fun settingsGuideScrollsCancelsAndRequiresSystemAuthentication() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("clipboardTestPin") == "2468")
        val initial = graph.settings.secureClipboardEnabled
        val count = graph.secureClipboard.count()
        Device.onMain { graph.settings.secureClipboardEnabled = false }
        val activity = Device.instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val monitor = Device.instrumentation.addMonitor(SecureClipboardUnlockActivity::class.java.name, null, false)
        try {
            val category = context.getString(R.string.settings_privacy)
            Device.onMain {
                assertTrue(activity.window.decorView.findViewWithTag<android.view.View>(R.string.settings_privacy).performClick())
            }
            Device.await { Device.findText(category) != null }
            tapSetting(activity, R.string.secure_clipboard_enable_setting)
            checkReadingWindow()
            click(R.string.cancel)
            Device.await { activity.hasWindowFocus() }
            assertFalse(graph.settings.secureClipboardEnabled)
            assertEquals(0, monitor.hits)
            tapSetting(activity, R.string.secure_clipboard_enable_setting)
            click(R.string.clipboard_guide_continue)
            ForegroundClipboardFlowTest().enterPublicPin()
            Device.await { graph.settings.secureClipboardEnabled }
            Device.await { activity.hasWindowFocus() }
            assertNull(Device.findText(context.getString(R.string.clipboard_guide_continue)))
            assertEquals(1, monitor.hits)
            tapSetting(activity, R.string.clipboard_guide_title)
            Device.await { Device.findText(context.getString(android.R.string.ok)) != null }
            assertNull(Device.findText(context.getString(R.string.clipboard_guide_continue)))
            assertEquals(count, graph.secureClipboard.count())
        } finally {
            Device.instrumentation.removeMonitor(monitor)
            Device.onMain { activity.finish(); graph.settings.secureClipboardEnabled = initial }
        }
    }

    @Test fun managerAndShareCancelWithoutUnlockingAndRecreationDropsSharedDraft() {
        val initial = graph.settings.secureClipboardEnabled
        val count = graph.secureClipboard.count()
        Device.onMain { graph.settings.secureClipboardEnabled = false }
        val monitor = Device.instrumentation.addMonitor(SecureClipboardUnlockActivity::class.java.name, null, false)
        try {
            val manager = Device.instrumentation.startActivitySync(Intent(context, SecureClipboardManagerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            click(R.string.enable_secure_clipboard)
            click(R.string.cancel)
            Device.onMain { manager.finish() }
            val share = Device.instrumentation.startActivitySync(Intent(Intent.ACTION_SEND)
                .setClass(context, ClipboardImportActivity::class.java).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "public guide fixture").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            click(R.string.enable_secure_clipboard)
            Device.await { Device.findText(context.getString(R.string.clipboard_guide_continue)) != null }
            assertNull(Device.findText("public guide fixture"))
            Device.onMain { share.recreate() }
            Device.await { share.isDestroyed && Device.findText(context.getString(R.string.clipboard_guide_continue)) == null }
            assertEquals(0, monitor.hits)
            assertEquals(count, graph.secureClipboard.count())
            assertFalse(graph.settings.secureClipboardEnabled)
        } finally {
            Device.instrumentation.removeMonitor(monitor)
            Device.onMain { graph.settings.secureClipboardEnabled = initial }
        }
    }

    @Test fun sharePreviewRequiresVerificationAndLosingFocusDiscardsItBeforeSave() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("clipboardTestPin") == "2468")
        val enabled = graph.settings.secureClipboardEnabled
        val count = graph.secureClipboard.count()
        val publicText = "public focus fixture"
        Device.onMain { graph.settings.secureClipboardEnabled = false }
        val share = Device.instrumentation.startActivitySync(Intent(Intent.ACTION_SEND)
            .setClass(context, ClipboardImportActivity::class.java).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, publicText).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            click(R.string.enable_secure_clipboard)
            click(R.string.clipboard_guide_continue)
            ForegroundClipboardFlowTest().enterPublicPin()
            Device.await("Preview must return to the focused share page") {
                share.hasWindowFocus() && Device.findText(publicText) != null
            }
            assertEquals(count, graph.secureClipboard.count())
            Device.shell("cmd statusbar expand-notifications")
            Device.await("Opening the notification shade must revoke the visible preview") { share.isFinishing }
            Device.shell("cmd statusbar collapse")
            assertEquals(count, graph.secureClipboard.count())
            assertNull(Device.findText(publicText))
        } finally {
            Device.shell("cmd statusbar collapse")
            Device.onMain { share.finish(); graph.settings.secureClipboardEnabled = enabled }
        }
    }

    private fun tapSetting(activity: android.app.Activity, id: Int) {
        Device.onMain {
            val matches = ArrayList<android.view.View>()
            activity.window.decorView.findViewsWithText(matches, context.getString(id), android.view.View.FIND_VIEWS_WITH_TEXT)
            val target = matches.first { it.isShown && it is android.widget.TextView && it.text == context.getString(id) }
            target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height), true)
            assertTrue(target.isEnabled && target.getGlobalVisibleRect(Rect()))
            target.performClick()
        }
    }

    private fun checkReadingWindow() {
        val next = context.getString(R.string.clipboard_guide_continue)
        Device.await { Device.findText(next)?.isVisibleToUser == true }
        if (android.os.Build.VERSION.SDK_INT < 29) return
        Device.onMain {
            val root = WindowInspector.getGlobalWindowViews().single { it.hasWindowFocus() }
            val message = requireNotNull(root.findViewById<View>(android.R.id.message))
            val scroll = generateSequence(message.parent as? View) { it.parent as? View }
                .first { it.canScrollVertically(1) }
            val button = requireNotNull(root.findViewById<View>(android.R.id.button1))
            val area = Rect()
            val action = Rect()
            assertTrue(scroll.getGlobalVisibleRect(area) && button.getGlobalVisibleRect(action) && area.bottom <= action.top)
            scroll.scrollBy(0, area.height())
            assertTrue(scroll.scrollY > 0 && button.getGlobalVisibleRect(action))
        }
    }

    private fun click(id: Int) {
        val text = context.getString(id)
        if (id == R.string.clipboard_guide_continue) Device.await {
            Device.findText(text)?.let { it.isEnabled && it.window?.isFocused == true } == true
        }
        Device.click(text)
    }
}
