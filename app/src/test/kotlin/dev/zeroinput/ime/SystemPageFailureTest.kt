package dev.zeroinput.ime

import android.app.Activity
import android.app.Instrumentation
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityOptionsCompat
import com.google.android.material.checkbox.MaterialCheckBox
import dev.zeroinput.ai.api.DeviceCapabilityScope
import dev.zeroinput.ai.api.DeviceStage6Capability
import dev.zeroinput.ime.ai.AiConfigurationState
import dev.zeroinput.ime.ai.AiToolTaskActivity
import dev.zeroinput.ime.localmodel.DictationPermissionActivity
import dev.zeroinput.ime.localmodel.LocalModelCatalog
import dev.zeroinput.ime.localmodel.LocalModelStore
import dev.zeroinput.ime.ai.device.AiDeviceAgentActivity
import dev.zeroinput.ime.ai.device.DeviceAgentSettingsActivity
import dev.zeroinput.ime.ai.page.PageReferenceSettingsActivity
import dev.zeroinput.ime.clipboardguard.ClipboardGuardSettingsActivity
import dev.zeroinput.ime.clipboardguard.ClipboardGuardSettingsView
import dev.zeroinput.ime.dictionaries.DictionaryManagerActivity
import dev.zeroinput.ime.dictionaries.DictionarySource
import dev.zeroinput.ime.settings.KeyboardAppearanceActivity
import dev.zeroinput.ime.settings.showAboutDialog
import dev.zeroinput.userdata.AiConfiguration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowInstrumentation
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class, shadows = [SystemPageFailureTest.Launches::class])
class SystemPageFailureTest {
    @Implements(Instrumentation::class)
    class Launches : ShadowInstrumentation() {
        companion object {
            var failure: RuntimeException? = null
            var attempts = 0
        }

        @Implementation
        override fun execStartActivity(
            who: Context, contextThread: IBinder?, token: IBinder?, target: Activity?, intent: Intent,
            requestCode: Int, options: Bundle?,
        ): Instrumentation.ActivityResult? {
            failure?.let { attempts++; throw it }
            return super.execStartActivity(who, contextThread, token, target, intent, requestCode, options)
        }
    }

    @Test fun agentPickerRequiresDisclosureAndCanRetryAfterDenialOrCancellation() = page<AiDeviceAgentActivity> {
        fun choose() = invokeAction("chooseAttachment")
        choose()
        assertNull(shadowOf(this).nextStartedActivityForResult)
        graph.settings.apply {
            deviceAgentScope = DeviceCapabilityScope.FULL_SUPPORT
            deviceAgentDisclosureAccepted = true
            deviceAgentStage6DisclosureAccepted = true
            deviceAgentStage6Capabilities = setOf(DeviceStage6Capability.FILES)
            deviceAgentEnabled = true
        }
        verifyLaunch(Intent.ACTION_OPEN_DOCUMENT, picker = true) { choose() }
    }

    @Test fun revocationWhilePickingKeepsTheAttachmentErrorUntilExplicitlySkipped() = page<AiDeviceAgentActivity> {
        graph.settings.apply {
            deviceAgentScope = DeviceCapabilityScope.ALLOWLIST
            deviceAgentDisclosureAccepted = true
            deviceAgentStage6DisclosureAccepted = true
            deviceAgentStage6Capabilities = setOf(DeviceStage6Capability.FILES)
            deviceAgentEnabled = true
        }
        val views = window.decorView.descendants().filterIsInstance<TextView>()
        val options = views.single { it.text.toString() == getString(R.string.ai_task_options) }
        options.performClick()
        views.single { it.text.toString() == getString(R.string.ai_device_agent_activity_add_file) }.performClick()
        val picker = checkNotNull(shadowOf(this).nextStartedActivityForResult)
        assertArrayEquals(arrayOf("text/plain"), picker.intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
        options.performClick()
        graph.settings.deviceAgentStage6Capabilities = emptySet()
        val result = Intent().setData(Uri.parse("content://fixture/document/1"))
        activityResultRegistry.dispatchResult(picker.requestCode, Activity.RESULT_OK, result)
        idle()
        val message = views.single { it.text.toString() == getString(R.string.ai_device_agent_attachment_disabled) }
        val skip = views.single { it.text.toString() == getString(R.string.ai_device_agent_attachment_skip) }
        assertTrue(message.isShown)
        assertTrue(skip.isShown && skip.isEnabled)
        assertFalse(graph.deviceAgentCoordinator.hasActiveTask)
        skip.performClick()
        assertTrue(message.text.isEmpty())
        assertFalse(skip.isShown)
    }

    @Test fun interruptedDocumentCheckNeverRestoresThePreviousTargetOrSilentlySkipsTheFirst() {
        val host = Robolectric.buildActivity(AiDeviceAgentActivity::class.java).setup()
        val activity = host.get()
        val source = AttachmentProvider()
        val authority = "public-device-documents"
        source.attachInfo(activity, android.content.pm.ProviderInfo().apply { this.authority = authority })
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(authority, source)
        val prefix = "content://$authority/"
        val views = activity.window.decorView.descendants().filterIsInstance<TextView>()
        fun label(id: Int) = views.singleOrNull { it.text.toString() == activity.getString(id) }
        fun select(uri: String?) {
            activity.invokeAction("chooseAttachment")
            val picker = checkNotNull(shadowOf(activity).nextStartedActivityForResult)
            val code = if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK
            activity.activityResultRegistry.dispatchResult(picker.requestCode, code, uri?.let { Intent().setData(Uri.parse(it)) })
            idle()
        }
        fun finishCheck() {
            source.release.countDown()
            activity.graph.deviceAttachmentExecutor.submit {}.get(5, TimeUnit.SECONDS)
            idle()
        }
        try {
            activity.graph.settings.apply {
                deviceAgentScope = DeviceCapabilityScope.ALLOWLIST
                deviceAgentDisclosureAccepted = true
                deviceAgentStage6DisclosureAccepted = true
                deviceAgentStage6Capabilities = setOf(DeviceStage6Capability.FILES)
                deviceAgentEnabled = true
            }
            for (withPrevious in listOf(false, true)) {
                if (withPrevious) {
                    source.reset()
                    select(prefix.padEnd(256, 'a'))
                    assertTrue(source.started.await(5, TimeUnit.SECONDS))
                    finishCheck()
                    assertNotNull(label(R.string.ai_device_agent_activity_file_selected))
                    select(null)
                    assertNotNull(label(R.string.ai_device_agent_activity_file_selected))
                }
                source.reset()
                select(prefix + "pending")
                assertTrue(source.started.await(5, TimeUnit.SECONDS))
                assertNull(label(R.string.ai_device_agent_activity_file_selected))
                assertNotNull(label(R.string.ai_device_agent_attachment_checking))
                host.pause().stop().restart().start().resume()
                finishCheck()
                assertNull(label(R.string.ai_device_agent_activity_file_selected))
                assertNotNull(label(R.string.ai_device_agent_attachment_interrupted))
                val skip = requireNotNull(label(R.string.ai_device_agent_attachment_skip))
                assertTrue(skip.isEnabled)
                skip.performClick()
                assertNull(label(R.string.ai_device_agent_attachment_interrupted))
            }
            for (uri in listOf(prefix.padEnd(257, 'x'), prefix + Uri.encode("文".repeat(26)))) {
                source.reset()
                select(uri)
                assertEquals(1L, source.started.count)
                assertNotNull(label(R.string.ai_device_agent_attachment_target_invalid))
                requireNotNull(label(R.string.ai_device_agent_attachment_skip)).performClick()
            }
        } finally { source.release.countDown(); host.pause().stop().destroy() }
    }

    private class AttachmentProvider : android.content.ContentProvider() {
        var started = CountDownLatch(1)
        var release = CountDownLatch(1)
        fun reset() { started = CountDownLatch(1); release = CountDownLatch(1) }
        override fun onCreate() = true
        override fun getType(uri: Uri): String {
            started.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            return "text/plain"
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): android.database.Cursor? = null
        override fun insert(uri: Uri, values: android.content.ContentValues?): Uri? = null
        override fun update(uri: Uri, values: android.content.ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    }

    @Test fun imagePickerCanRetryAfterDenialOrCancellation() = page<KeyboardAppearanceActivity> {
        verifyLaunch(Intent.ACTION_OPEN_DOCUMENT, picker = true) { invokeAction("chooseImage") }
    }

    @Test fun sourceBrowserCanRetryAfterDenial() = page<DictionaryManagerActivity> {
        val visit = javaClass.getDeclaredMethod("visitSource", DictionarySource::class.java).apply { isAccessible = true }
        verifyLaunch(Intent.ACTION_VIEW) { visit.invoke(this, DictionarySource.WANXIANG) }
    }

    @Test fun aboutLinksCanRetryAfterDenial() = page<KeyboardAppearanceActivity> {
        verifyLaunch(Intent.ACTION_VIEW) {
            showAboutDialog(this)
            confirm()
            val list = dialog().listView
            list.performItemClick(null, 0, list.adapter.getItemId(0))
        }
    }

    @Test fun pageReferencesStillRequireDisclosureOnRetry() = page<PageReferenceSettingsActivity> {
        verifyLaunch(Settings.ACTION_ACCESSIBILITY_SETTINGS) {
            window.decorView.descendants().filterIsInstance<TextView>()
                .first { it.text.toString() == getString(R.string.ai_page_authorize) }.performClick()
            confirm()
        }
        assertFalse(graph.settings.aiPageReferencesEnabled)
    }

    @Test fun agentSettingsStillRequireAcknowledgementOnRetry() = page<DeviceAgentSettingsActivity> {
        val state = graph.javaClass.getDeclaredField("aiConfigurationState").apply { isAccessible = true }
            .get(graph) as AiConfigurationState
        state.publish(state.revoke(), AiConfiguration(enabled = true), explicitControl = true)
        verifyLaunch(Settings.ACTION_ACCESSIBILITY_SETTINGS) {
            invokeAction("explainAndOpenSettings")
            idle()
            val disclosure = dialog()
            assertFalse(disclosure.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
            checkNotNull(disclosure.window).decorView.descendants().filterIsInstance<MaterialCheckBox>().single().isChecked = true
            confirm()
        }
    }

    @Test fun overlayPermissionStillRequiresConfirmationOnRetry() = page<ClipboardGuardSettingsActivity> {
        val screen = window.decorView.descendants().filterIsInstance<ClipboardGuardSettingsView>().single()
        verifyLaunch(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, picker = true) {
            screen.onOverlayPermission()
            confirm()
        }
    }

    private class DeniedPermission(private val failure: RuntimeException) : ActivityResultLauncher<String>() {
        var attempts = 0
        override fun getContract() = ActivityResultContracts.RequestPermission()
        override fun launch(input: String, options: ActivityOptionsCompat?) { attempts++; throw failure }
        override fun unregister() = Unit
    }

    @Test @Config(sdk = [36])
    fun notificationFailureRetiresTheRequestAndLeavesBackgroundWorkOff() = page<AiToolTaskActivity> {
        val picker = javaClass.getDeclaredField("notificationPermission").apply { isAccessible = true }
        val request = javaClass.getDeclaredField("notificationRequestData").apply { isAccessible = true }
        val notify = javaClass.getDeclaredMethod("notifications", Boolean::class.javaPrimitiveType).apply { isAccessible = true }
        for (failure in listOf(SecurityException(), ActivityNotFoundException())) {
            val denied = DeniedPermission(failure)
            picker.set(this, denied)
            notify.invoke(this, true)
            confirm()
            assertEquals(1, denied.attempts)
            assertEquals(-1L, request.getLong(this))
            for (flag in listOf("notificationOptIn", "backgroundOptIn")) {
                assertFalse(javaClass.getDeclaredField(flag).apply { isAccessible = true }.getBoolean(this))
            }
        }
    }

    @Test fun unavailableDictationPermissionPageClosesWithoutRecording() {
        for (failure in listOf(SecurityException(), ActivityNotFoundException())) {
            val controller = Robolectric.buildActivity(DictationPermissionActivity::class.java)
            val activity = controller.get()
            val models = activity.graph.localModels
            val catalog = LocalModelCatalog.entries.first { it.release.id == LocalModelCatalog.DICTATION_ID }
            @Suppress("UNCHECKED_CAST")
            val installed = models.javaClass.getDeclaredField("installations").apply { isAccessible = true }
                .get(models) as java.util.concurrent.atomic.AtomicReference<Map<String, LocalModelStore.Status>>
            val old = installed.getAndSet(mapOf(catalog.release.id to LocalModelStore.Status(catalog.release, false)))
            try {
                activity.graph.settings.localDictationEnabled = true
                val denied = DeniedPermission(failure)
                activity.javaClass.getDeclaredField("permission").apply { isAccessible = true }.set(activity, denied)
                controller.create()
                try {
                    assertEquals(1, denied.attempts)
                    assertTrue(activity.isFinishing)
                } finally { controller.destroy() }
            } finally { installed.set(old) }
        }
    }

    private fun ComponentActivity.verifyLaunch(action: String, picker: Boolean = false, launch: () -> Unit) {
        for (failure in listOf(ActivityNotFoundException(), SecurityException())) {
            Launches.attempts = 0
            Launches.failure = failure
            try {
                launch()
                idle()
                assertEquals(1, Launches.attempts)
                assertNull(shadowOf(this).nextStartedActivityForResult)
            } finally { Launches.failure = null }
        }
        repeat(2) {
            launch()
            idle()
            val started = checkNotNull(shadowOf(this).nextStartedActivityForResult)
            assertEquals(action, started.intent.action)
            if (picker) activityResultRegistry.dispatchResult(started.requestCode, Activity.RESULT_CANCELED, null)
        }
    }

    private inline fun <reified T : ComponentActivity> page(test: T.() -> Unit) {
        val page = Robolectric.buildActivity(T::class.java).setup()
        try { page.get().test() } finally { page.pause().stop().destroy() }
    }

    private val Activity.graph get() = (application as ZeroInputApplication).graph
    private fun Activity.invokeAction(name: String) { javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(this) }
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun dialog() = ShadowDialog.getLatestDialog() as AlertDialog
    private fun confirm() {
        dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        idle()
    }
    private fun View.descendants(): List<View> = listOf(this) + if (this is ViewGroup)
        (0 until childCount).flatMap { getChildAt(it).descendants() } else emptyList()
}
