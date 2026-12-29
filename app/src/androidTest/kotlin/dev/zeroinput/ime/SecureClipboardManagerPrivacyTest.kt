package dev.zeroinput.ime

import android.content.Intent
import android.app.Activity
import android.app.Instrumentation
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.textfield.TextInputLayout
import dev.zeroinput.ime.settings.SecureClipboardManagerActivity
import dev.zeroinput.ime.settings.SecureClipboardManagerView
import dev.zeroinput.ime.auth.AuthenticationBroker
import dev.zeroinput.ime.auth.SecureClipboardUnlockActivity
import dev.zeroinput.security.AuthenticationGrant
import dev.zeroinput.userdata.SecureClipboardVault
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

@SdkSuppress(minSdkVersion = 29)
class SecureClipboardManagerPrivacyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val graph get() = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph

    @Test fun maskedBodyAndLabelRejectTheWholeOverBudgetEditAndClearFeedbackAfterCorrection() =
        withUnlockedActivity { activity, _ ->
            onMain {
                val screen = views(activity.window.decorView).filterIsInstance<SecureClipboardManagerView>().single()
                screen.onAddRequested()
                val root = WindowInspector.getGlobalWindowViews().single {
                    views(it).filterIsInstance<TextInputLayout>().size == 2
                }
                val fields = views(root).filterIsInstance<TextInputLayout>()
                val limits = listOf(SecureClipboardVault.MAX_LABEL_LENGTH, SecureClipboardVault.MAX_VALUE_LENGTH)
                fields.zip(limits).forEach { (field, limit) ->
                    val text = checkNotNull(field.editText?.text)
                    val error = activity.getString(R.string.secure_clipboard_edit_too_long, limit)
                    text.append("a".repeat(limit - 1))
                    text.append("bc")
                    assertEquals(limit - 1, text.length)
                    assertEquals(error, field.error?.toString())
                    text.append('d')
                    assertEquals(limit, text.length)
                    assertNull(field.error)
                    text.append('e')
                    assertEquals(limit, text.length)
                    assertEquals(error, field.error?.toString())
                    text.replace(limit - 1, limit, "fg")
                    assertTrue(text.last() == 'd')
                    assertEquals(error, field.error?.toString())
                    text.replace(limit - 1, limit, "h")
                    assertTrue(text.last() == 'h')
                    assertNull(field.error)
                }
                root.findViewById<View>(android.R.id.button2).performClick()
            }
        }

    @Test fun privateFieldsDisableCaptureAndClearOnDismiss() = withUnlockedActivity { activity, _ ->
        lateinit var fields: List<EditText>
        onMain {
            val screen = views(activity.window.decorView).filterIsInstance<SecureClipboardManagerView>().single()
            screen.onAddRequested()
            val root = WindowInspector.getGlobalWindowViews().single {
                views(it).filterIsInstance<EditText>().size == 2
            }
            fields = views(root).filterIsInstance<EditText>()
            fields.forEach { it.setText("public fixture") }
            assertTrue((root.layoutParams as WindowManager.LayoutParams).flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            fields.forEach { assertFalse(it.isSaveEnabled) }
            root.findViewById<View>(android.R.id.button2).performClick()
        }
        // Dialog dismissal dispatches its listener through the main looper.
        instrumentation.waitForIdleSync()
        onMain { fields.forEach { assertEquals("", it.text.toString()) } }
    }

    @Test fun metadataViewDisablesAutofillAndContentCapture() = withActivity { activity ->
        onMain {
            val screen = views(activity.window.decorView).filterIsInstance<SecureClipboardManagerView>().single()
            assertFalse(screen.isSaveEnabled)
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, screen.importantForAutofill)
            if (Build.VERSION.SDK_INT >= 30) {
                assertEquals(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS, screen.importantForContentCapture)
            }
        }
    }

    @Test fun disablingAndReenablingRetiresAnInitialAuthenticationAlreadyQueuedForDelivery() {
        val request = AtomicReference<String>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.component?.className != SecureClipboardUnlockActivity::class.java.name) return null
                request.set(intent.getStringExtra(SecureClipboardUnlockActivity.EXTRA_REQUEST_ID))
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            withActivity(startEnabled = true) { activity ->
                await { request.get() != null }
                val first = checkNotNull(request.getAndSet(null))
                lateinit var screen: SecureClipboardManagerView
                onMain {
                    screen = views(activity.window.decorView).filterIsInstance<SecureClipboardManagerView>().single()
                    AuthenticationBroker.complete(first, AuthenticationGrant.afterSuccessfulSystemAuthentication())
                    graph.settings.secureClipboardEnabled = false
                    graph.settings.secureClipboardEnabled = true
                }
                awaitOnMain { views(screen).filterIsInstance<android.widget.TextView>().any {
                    it.isShown && it.text == activity.getString(R.string.secure_clipboard_locked)
                } }
                onMain { screen.onReloadRequested() }
                await { request.get() != null }
                val second = checkNotNull(request.getAndSet(null))
                assertNotEquals(first, second)
                onMain { AuthenticationBroker.complete(second, null) }
                awaitOnMain { activity.isFinishing }
            }
        } finally { instrumentation.removeMonitor(monitor) }
    }

    @Test fun rejectedMetadataReadOffersReloadOnlyThroughFreshAuthentication() = withActivity { activity ->
        val requestId = AtomicReference<String>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.component?.className != SecureClipboardUnlockActivity::class.java.name) return null
                requestId.set(intent.getStringExtra(SecureClipboardUnlockActivity.EXTRA_REQUEST_ID))
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            lateinit var screen: SecureClipboardManagerView
            onMain {
                val worker = SecureClipboardManagerActivity::class.java.getDeclaredField("worker").apply { isAccessible = true }
                (worker.get(activity) as java.util.concurrent.ExecutorService).shutdownNow()
                screen = views(activity.window.decorView).filterIsInstance<SecureClipboardManagerView>().single()
                screen.onEnableRequested()
            }
            dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport.click(activity.getString(R.string.clipboard_guide_continue))
            await { requestId.get() != null }
            val firstRequest = checkNotNull(requestId.getAndSet(null))
            onMain { AuthenticationBroker.complete(firstRequest, AuthenticationGrant.afterSuccessfulSystemAuthentication()) }
            awaitOnMain { views(screen).filterIsInstance<android.widget.TextView>().any {
                it.text == activity.getString(R.string.secure_clipboard_load_failed)
            } }
            onMain { screen.onReloadRequested() }
            await { requestId.get() != null }
            val secondRequest = checkNotNull(requestId.getAndSet(null))
            assertNotEquals(firstRequest, secondRequest)
            onMain { AuthenticationBroker.complete(secondRequest, null) }
            awaitOnMain { activity.isFinishing }
        } finally { instrumentation.removeMonitor(monitor) }
    }

    @Test fun deleteConfirmationProtectsItsLabelAndClosesWithThePage() = withUnlockedActivity { activity, entry ->
        lateinit var dialogRoot: View
        onMain {
            val screen = views(activity.window.decorView).filterIsInstance<SecureClipboardManagerView>().single()
            screen.onDeleteRequested(entry)
            dialogRoot = WindowInspector.getGlobalWindowViews().single { it.findViewById<View>(android.R.id.button1) != null }
            assertTrue((dialogRoot.layoutParams as WindowManager.LayoutParams).flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, dialogRoot.importantForAutofill)
            if (Build.VERSION.SDK_INT >= 30) {
                assertEquals(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS, dialogRoot.importantForContentCapture)
            }
            activity.finish()
        }
        val deadline = android.os.SystemClock.uptimeMillis() + 5_000
        var detached = false
        while (!detached && android.os.SystemClock.uptimeMillis() < deadline) {
            onMain { detached = !dialogRoot.isAttachedToWindow }
            if (!detached) android.os.SystemClock.sleep(20)
        }
        assertTrue("Private dialog must leave the window with its Activity", detached)
    }

    @Test fun cancelledAdditionalAuthenticationClosesThePageAndNeverRestoresItsLabels() {
        val entry = graph.secureClipboard.add("public cancellation fixture", "public fixture",
            AuthenticationGrant.afterSuccessfulSystemAuthentication())
        try {
            withActivity { activity ->
                val requestId = AtomicReference<String>()
                val monitor = object : Instrumentation.ActivityMonitor() {
                    override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                        if (intent.component?.className != SecureClipboardUnlockActivity::class.java.name) return null
                        requestId.set(intent.getStringExtra(SecureClipboardUnlockActivity.EXTRA_REQUEST_ID))
                        return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                    }
                }
                instrumentation.addMonitor(monitor)
                try {
                    lateinit var screen: SecureClipboardManagerView
                    onMain {
                        screen = views(activity.window.decorView).filterIsInstance<SecureClipboardManagerView>().single()
                        screen.onEnableRequested()
                    }
                    dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport.click(
                        activity.getString(R.string.clipboard_guide_continue))
                    await { requestId.get() != null }
                    onMain { AuthenticationBroker.complete(checkNotNull(requestId.getAndSet(null)),
                        AuthenticationGrant.afterSuccessfulSystemAuthentication()) }
                    awaitOnMain { views(screen).filterIsInstance<android.widget.TextView>().any { it.text == entry.label } }
                    onMain {
                        screen.onDeleteRequested(entry)
                        val dialog = WindowInspector.getGlobalWindowViews().single {
                            it.findViewById<View>(android.R.id.button1) != null
                        }
                        dialog.findViewById<View>(android.R.id.button1).performClick()
                    }
                    // AlertDialog posts its click. Simulate leaving for authentication only after it launches.
                    await { requestId.get() != null }
                    onMain {
                        instrumentation.callActivityOnStop(activity)
                        assertFalse(views(screen).filterIsInstance<android.widget.TextView>().any { it.text == entry.label })
                        AuthenticationBroker.complete(checkNotNull(requestId.getAndSet(null)), null)
                    }
                    awaitOnMain { activity.isFinishing }
                    onMain {
                        assertFalse(views(screen).filterIsInstance<android.widget.TextView>().any { it.text == entry.label })
                    }
                } finally { instrumentation.removeMonitor(monitor) }
            }
        } finally {
            graph.secureClipboard.remove(entry.id, AuthenticationGrant.afterSuccessfulSystemAuthentication())
        }
    }

    @Test fun disablingTheVaultRemovesOpenConfirmationAndRows() = withUnlockedActivity { activity, entry ->
        lateinit var dialogRoot: View
        onMain {
            val screen = views(activity.window.decorView).filterIsInstance<SecureClipboardManagerView>().single()
            screen.onDeleteRequested(entry)
            dialogRoot = WindowInspector.getGlobalWindowViews().single { it.findViewById<View>(android.R.id.button1) != null }
            graph.settings.secureClipboardEnabled = false
        }
        awaitOnMain {
            val text = views(activity.window.decorView).filterIsInstance<android.widget.TextView>()
            !dialogRoot.isAttachedToWindow && text.none { it.text == entry.label } &&
                text.any { it.text == activity.getString(R.string.secure_clipboard_disabled) }
        }
    }

    private fun withUnlockedActivity(
        test: (SecureClipboardManagerActivity, dev.zeroinput.userdata.SecureClipboardMetadata) -> Unit,
    ) {
        val entry = graph.secureClipboard.add("public label", "public fixture",
            AuthenticationGrant.afterSuccessfulSystemAuthentication())
        val requestId = AtomicReference<String>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.component?.className != SecureClipboardUnlockActivity::class.java.name) return null
                requestId.set(intent.getStringExtra(SecureClipboardUnlockActivity.EXTRA_REQUEST_ID))
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            withActivity { activity ->
                onMain {
                    views(activity.window.decorView).filterIsInstance<SecureClipboardManagerView>().single().onEnableRequested()
                }
                dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport.click(activity.getString(R.string.clipboard_guide_continue))
                await { requestId.get() != null }
                onMain { AuthenticationBroker.complete(checkNotNull(requestId.get()), AuthenticationGrant.afterSuccessfulSystemAuthentication()) }
                awaitOnMain { views(activity.window.decorView).filterIsInstance<android.widget.TextView>().any { it.text == entry.label } }
                test(activity, entry)
            }
        } finally {
            instrumentation.removeMonitor(monitor)
            graph.secureClipboard.remove(entry.id, AuthenticationGrant.afterSuccessfulSystemAuthentication())
        }
    }

    private fun awaitOnMain(condition: () -> Boolean) {
        val deadline = android.os.SystemClock.uptimeMillis() + 5_000
        var complete = false
        while (!complete && android.os.SystemClock.uptimeMillis() < deadline) {
            onMain { complete = condition() }
            if (!complete) android.os.SystemClock.sleep(20)
        }
        assertTrue("Manager state did not settle", complete)
    }

    private fun await(condition: () -> Boolean) {
        val deadline = android.os.SystemClock.uptimeMillis() + 5_000
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            android.os.SystemClock.sleep(20)
        }
        assertTrue("Authentication request did not start", condition())
    }

    private fun withActivity(startEnabled: Boolean = false, test: (SecureClipboardManagerActivity) -> Unit) {
        val enabled = graph.settings.secureClipboardEnabled
        onMain { graph.settings.secureClipboardEnabled = startEnabled }
        var activity: SecureClipboardManagerActivity? = null
        try {
            activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, SecureClipboardManagerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as SecureClipboardManagerActivity
            test(activity)
        } finally {
            onMain { activity?.finish(); graph.settings.secureClipboardEnabled = enabled }
            instrumentation.waitForIdleSync()
        }
    }

    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()

    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }
}
