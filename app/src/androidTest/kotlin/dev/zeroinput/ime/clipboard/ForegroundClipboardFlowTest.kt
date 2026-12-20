package dev.zeroinput.ime.clipboard

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.textstego.StegoVaultPlatformTest
import dev.zeroinput.security.AuthenticationGrant
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ForegroundClipboardFlowTest {
    private val context get() = Device.context
    private val graph get() = (context.applicationContext as ZeroInputApplication).graph

    @Test fun nonDefaultKeyboardImportsTwoPublicCopiesThenAuthenticatesEachSourceAndSavesANewEntry() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("publicClipboardPrototype") == "true" && args.getString("clipboardTestPin") == "2468")
        assumeTrue(graph.secureClipboard.count() == 0)
        assumeTrue(Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.startsWith(context.packageName) == false)
        val options = graph.clipboardGuardPreferences.options
        val enabled = graph.settings.secureClipboardEnabled
        assumeTrue(!options.listening)
        try {
            Device.onMain {
                graph.settings.secureClipboardEnabled = true
                graph.clipboardGuardPreferences.options = options.copy(foregroundImport = true)
            }
            repeat(2) { index ->
                val expected = if (index == 0) "public guard fixture" else "public second fixture"
                if (index == 0) {
                    Device.startSource()
                    Device.click("Copy public fixture")
                } else {
                    val source = Device.instrumentation.startActivitySync(Intent(context,
                        dev.zeroinput.ime.testing.InputFixtureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        as dev.zeroinput.ime.testing.InputFixtureActivity
                    Device.await { source.hasWindowFocus() }
                    Device.onMain {
                        source.editor.setText(expected)
                        source.editor.selectAll()
                        assertTrue(source.editor.onTextContextMenuItem(android.R.id.copy))
                    }
                }
                val page = Device.instrumentation.startActivitySync(Intent(context, ForegroundClipboardImportActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Device.await("Private import did not gain focus") { page.hasWindowFocus() }
                click(R.string.import_read)
                Device.await("Public clipboard sample unavailable") { Device.findText(context.getString(R.string.clipboard_import_authenticate)) != null }
                assertFalse(Device.findText(expected)?.window?.isFocused == true)
                click(R.string.clipboard_import_authenticate)
                enterPublicPin()
                Device.await("Authenticated preview missing") { Device.findText(context.getString(R.string.save)) != null }
                assertNotNull(Device.findText(expected))
                click(if (index == 0) R.string.save else R.string.import_save_clear)
                Device.await("Explicit add did not commit") { graph.secureClipboard.count() == index + 1 && page.isFinishing }
            }
            val entries = graph.secureClipboard.summaries()
            val sources = entries.map { it.id }
            val manager = Device.instrumentation.startActivitySync(Intent(context,
                dev.zeroinput.ime.settings.SecureClipboardManagerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            enterPublicPin()
            Device.await("Authenticated manager must show the assembly action") {
                manager.hasWindowFocus() && Device.findText(context.getString(R.string.assembly_title)) != null
            }
            click(R.string.assembly_title)
            Device.await { Device.findText(context.getString(R.string.assembly_select)) != null }
            val time = java.text.DateFormat.getDateTimeInstance()
            entries.forEachIndexed { index, entry ->
                val number = context.getString(R.string.secure_clipboard_ordinal, index + 1)
                Device.click(number + " · " + time.format(java.util.Date(entry.updatedAtEpochMillis)))
            }
            click(R.string.assembly_title)
            Device.await { manager.isFinishing || Device.findText(context.getString(R.string.assembly_part, 1)) != null }
            for (i in 1..2) {
                click(R.string.clipboard_import_authenticate)
                enterPublicPin()
                Device.click(context.getString(R.string.assembly_join, i))
            }
            click(R.string.assembly_auth_save)
            enterPublicPin()
            assertEquals(2, graph.secureClipboard.count())
            click(R.string.assembly_save)
            Device.await { graph.secureClipboard.count() == 3 }
            val added = graph.secureClipboard.summaries().single { it.id !in sources }
            assertTrue(graph.secureClipboard.read(added.id, grant()) == "public second fixturepublic guard fixture")
        } finally {
            Device.onMain {
                graph.clipboardGuardPreferences.options = options
                graph.settings.secureClipboardEnabled = enabled
            }
            graph.secureClipboard.summaries().forEach { graph.secureClipboard.remove(it.id, grant()) }
        }
    }

    @Test fun recreationAndForgedNavigationCannotRestoreAPreviewOrStartAnAcquisition() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("publicClipboardPrototype") == "true")
        val enabled = graph.settings.secureClipboardEnabled
        val options = graph.clipboardGuardPreferences.options
        val component = android.content.ComponentName(context, ForegroundClipboardImportActivity::class.java)
        @Suppress("DEPRECATION")
        assertFalse(context.packageManager.getActivityInfo(component, 0).exported)
        val count = graph.secureClipboard.count()
        try {
            Device.onMain {
                graph.settings.secureClipboardEnabled = true
                graph.clipboardGuardPreferences.options = options.copy(
                    clearMode = dev.zeroinput.ime.clipboardguard.ClipboardClearMode.NONE, foregroundImport = true)
            }
            val fake = Intent(Intent.ACTION_SEND).setComponent(component).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "forged public fixture").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val page = Device.instrumentation.startActivitySync(fake)
            Device.await { page.hasWindowFocus() }
            assertNotNull(Device.findText(context.getString(R.string.import_read)))
            assertNull(Device.findText(context.getString(R.string.clipboard_import_authenticate)))
            assertNull(Device.findText("forged public fixture"))
            Device.onMain { page.recreate() }
            Device.await { page.isDestroyed }
            assertEquals(count, graph.secureClipboard.count())
        } finally {
            Device.onMain {
                graph.clipboardGuardPreferences.options = options
                graph.settings.secureClipboardEnabled = enabled
            }
        }
    }

    private fun click(id: Int) = Device.click(context.getString(id))
    private fun grant() = AuthenticationGrant.afterSuccessfulSystemAuthentication()

    @Test fun deletingASavedFragmentRequiresConfirmationAndKeepsTheOtherEntry() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("clipboardTestPin") == "2468")
        assumeTrue(graph.secureClipboard.count() == 0)
        val enabled = graph.settings.secureClipboardEnabled
        val keep = graph.secureClipboard.add("public keep", "first fixture", grant())
        try {
            val remove = graph.secureClipboard.add("public remove", "second fixture", grant())
            try {
                Device.onMain { graph.settings.secureClipboardEnabled = true }
                val page = Device.instrumentation.startActivitySync(Intent(context,
                    dev.zeroinput.ime.settings.SecureClipboardManagerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                try {
                    enterPublicPin()
                    fun openDelete() {
                        Device.await { page.hasWindowFocus() && Device.findText(remove.label) != null }
                        Device.onMain {
                            val labels = ArrayList<View>()
                            page.window.decorView.findViewsWithText(labels, remove.label, View.FIND_VIEWS_WITH_TEXT)
                            val row = labels.single().parent.parent as View
                            val actions = ArrayList<View>()
                            row.findViewsWithText(actions, context.getString(R.string.delete_secure_item),
                                View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                            assertTrue(actions.single().performClick())
                        }
                    }
                    openDelete()
                    click(R.string.cancel)
                    assertEquals(2, graph.secureClipboard.count())
                    openDelete()
                    click(R.string.delete)
                    assertEquals(2, graph.secureClipboard.count())
                    enterPublicPin()
                    // A concurrent summary read is deliberately cancelled by the removal generation.
                    Device.await { Device.findText(context.getString(R.string.management_reload))?.isEnabled == true }
                    assertEquals(listOf(keep.id), graph.secureClipboard.summaries().map { it.id })
                    assertTrue(Device.findText(keep.label) == null && Device.findText(remove.label) == null)
                    click(R.string.management_reload)
                    enterPublicPin()
                    Device.await { Device.findText(keep.label) != null && Device.findText(remove.label) == null }
                } finally { Device.onMain { page.finish() } }
            } finally { graph.secureClipboard.remove(remove.id, grant()) }
        } finally {
            graph.secureClipboard.remove(keep.id, grant())
            Device.onMain { graph.settings.secureClipboardEnabled = enabled }
        }
    }

    internal fun enterPublicPin() {
        if (Build.VERSION.SDK_INT >= 36) { StegoVaultPlatformTest().authenticate(); return }
        Device.await("System credential page should have focus") {
            Device.shell("dumpsys window").lineSequence().any {
                it.contains("mCurrentFocus=") && (it.contains("ConfirmLock") || it.contains("BiometricPrompt"))
            }
        }
        // The password Activity can be focused while its entry widget is still being attached.
        fun entry() = Device.roots().filter { it.window?.isFocused == true && it.packageName == "com.android.settings" }
            .firstNotNullOfOrNull { root -> root.findAccessibilityNodeInfosByViewId("com.android.settings:id/password_entry")
                .firstOrNull { it.isEnabled && it.isPassword } }
        Device.await("System PIN field must be ready") { entry() != null }
        val bounds = android.graphics.Rect()
        checkNotNull(entry()).getBoundsInScreen(bounds)
        Device.shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
        Device.await("System PIN field must own focus") { entry()?.isFocused == true }
        Device.instrumentation.uiAutomation.waitForIdle(450, 4000)
        Device.shell("input text 2468")
        Device.shell("input keyevent KEYCODE_ENTER")
        Device.await("System credential window should be dismissed") {
            Device.shell("dumpsys window").lineSequence().none { it.contains("mCurrentFocus=") && it.contains("ConfirmLock") }
        }
    }
}
