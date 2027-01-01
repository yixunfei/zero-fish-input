package dev.zeroinput.ime.ai.device

import android.content.Intent
import android.net.TrafficStats
import android.os.Bundle
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ai.api.DeviceActionCategory
import dev.zeroinput.ai.api.DeviceAgentEvent
import dev.zeroinput.ai.api.DeviceApprovalMode
import dev.zeroinput.ai.api.DeviceCapabilityScope
import dev.zeroinput.ai.api.DeviceScreenSnapshot
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.userdata.AiConfiguration
import dev.zeroinput.userdata.AiProviderProfile
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class DeviceListWorkflowPlatformTest {
    private val device = InstrumentationRegistry.getInstrumentation()
    private val context get() = device.targetContext
    private val graph get() = (context.applicationContext as ZeroInputApplication).graph
    private val automation by lazy { device.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES) }
    private val fixture get() = device.context.packageName
    private val events = CopyOnWriteArrayList<DeviceAgentEvent>()
    private var observer: AutoCloseable? = null
    private var previous: Previous? = null
    private var page: AiDeviceAgentActivity? = null

    @Before fun enableOnlyTheOfflinePublicDeviceFixture() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicDeviceListWorkflow") == "true")
        assertTrue(shell("dumpsys connectivity").contains("Active default network: none"))
        val settings = graph.settings
        previous = Previous(
            settings.learningEnabled, settings.incognitoMode, graph.deviceAgentPolicySnapshot(),
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0),
        )
        control {
            val profile = AiProviderProfile("public-fixture", "Public fixture", "https://example.invalid/v1",
                "unused-public-fixture-key", listOf("public-fixture-model"), "public-fixture-model")
            graph.updateAiConfiguration(AiConfiguration(enabled = true, networkAllowed = true,
                providers = listOf(profile), selectedProviderId = profile.id), it)
        }
        onMain {
            graph.deviceAgentCoordinator.clearTimeline()
            settings.learningEnabled = true
            settings.incognitoMode = false
            settings.deviceAgentEnabled = true
            settings.deviceAgentDisclosureAccepted = true
            settings.deviceAgentScope = DeviceCapabilityScope.ALLOWLIST
            settings.deviceAgentApprovalMode = DeviceApprovalMode.SAFE_AUTOMATIC
            settings.deviceAgentAllowScreenshots = true
            settings.deviceAgentAllowedPackages = setOf(fixture)
            settings.deviceAgentAllowedCategories = DeviceActionCategory.entries.toSet()
        }
        shell("run-as $fixture rm -f files/${PublicDeviceListActivity.COUNTER} " +
            "files/${PublicDeviceListActivity.SENSITIVE} files/${PublicDeviceListActivity.SEARCH}")
        val service = "${context.packageName}/dev.zeroinput.ime.ai.device.DeviceAgentAccessibilityService"
        shell("settings put secure enabled_accessibility_services $service")
        shell("settings put secure accessibility_enabled 1")
        await("Device agent does not connect") { graph.deviceAgentBroker.connected }
        observer = graph.deviceAgentCoordinator.observe(events::add)
    }

    @After fun restoreFixtureDevice() {
        val saved = previous ?: return
        observer?.close()
        onMain {
            graph.deviceAgentCoordinator.stop()
            page?.finish()
        }
        shell("input keyevent KEYCODE_HOME")
        if (saved.services.isNullOrBlank() || saved.services == "null") {
            shell("settings delete secure enabled_accessibility_services")
        } else {
            shell("settings put secure enabled_accessibility_services ${saved.services}")
        }
        shell("settings put secure accessibility_enabled ${saved.accessibility}")
        onMain {
            val settings = graph.settings
            settings.learningEnabled = saved.learning
            settings.incognitoMode = saved.incognito
            settings.deviceAgentEnabled = saved.policy.enabled
            settings.deviceAgentDisclosureAccepted = saved.policy.disclosureAccepted
            settings.deviceAgentScope = saved.policy.scope
            settings.deviceAgentApprovalMode = saved.policy.approvalMode
            settings.deviceAgentAllowScreenshots = saved.policy.allowScreenshots
            settings.deviceAgentAllowedPackages = saved.policy.allowedPackages
            settings.deviceAgentAllowedCategories = saved.policy.allowedCategories
        }
        control(graph::clearAiData)
    }

    @Test fun explicitOpenAndOverlayConsentProduceOneRealScrollAndNewVisibleMarker() {
        val rx = TrafficStats.getUidRxBytes(Process.myUid())
        val tx = TrafficStats.getUidTxBytes(Process.myUid())
        val startMemory = pss()
        val open = openAndAwaitApproval()
        assertEquals(0, actions())
        val approval = approvals().single()
        val beforeScrollMemory = pss()
        val scroll = SystemClock.elapsedRealtimeNanos()
        clickGlobal(R.string.ai_device_agent_approve)
        await("No local marker result") { events.any { it is DeviceAgentEvent.Completed || it is DeviceAgentEvent.Failed } }
        assertEquals(context.getString(R.string.ai_device_list_found),
            events.filterIsInstance<DeviceAgentEvent.Completed>().singleOrNull()?.message)
        val done = SystemClock.elapsedRealtimeNanos() - scroll
        assertEquals(1, actions())
        assertFalse(onMain { graph.deviceAgentCoordinator.approve(approval.call.callId, true) })
        assertEquals(1, approvals().size)
        assertEquals(1, events.filterIsInstance<DeviceAgentEvent.ActionFinished>().size)
        val rxAfter = TrafficStats.getUidRxBytes(Process.myUid())
        val txAfter = TrafficStats.getUidTxBytes(Process.myUid())
        assertTrue(rx < 0 || rxAfter == rx)
        assertTrue(tx < 0 || txAfter == tx)
        report("zi_list_ns", listOf(open, done, 2, actions()).joinToString(","))
        report("zi_list_pss_kib", listOf(startMemory, beforeScrollMemory, pss()).joinToString(","))
        report("zi_list_network", listOf(if (rx < 0) -1 else rxAfter - rx, if (tx < 0) -1 else txAfter - tx).joinToString(","))
        report("zi_list_fixture", fixtureHash())
    }

    @Test fun decliningScrollKeepsTheTargetUnchanged() {
        openAndAwaitApproval()
        clickGlobal(R.string.ai_device_agent_decline)
        await("Rejected local task remains active") { !graph.deviceAgentCoordinator.hasActiveTask }
        assertEquals(0, actions())
    }

    @Test fun describedListWithEditableSearchRowScrollsOnlyAfterApproval() {
        shell("run-as $fixture touch files/${PublicDeviceListActivity.SEARCH}")
        try {
            openAndAwaitApproval()
            assertEquals(0, actions())
            clickGlobal(R.string.ai_device_agent_approve)
            await("Described list did not complete") {
                events.any { it is DeviceAgentEvent.Completed || it is DeviceAgentEvent.Failed }
            }
            assertEquals(context.getString(R.string.ai_device_list_found),
                events.filterIsInstance<DeviceAgentEvent.Completed>().singleOrNull()?.message)
            assertEquals(1, actions())
            assertEquals(1, approvals().size)
        } finally { shell("run-as $fixture rm -f files/${PublicDeviceListActivity.SEARCH}") }
    }

    @Test fun foregroundChangeOrOldApprovalCannotScroll() {
        openAndAwaitApproval()
        val call = approvals().single().call
        shell("input keyevent KEYCODE_HOME")
        await("Window change did not revoke the task") { !graph.deviceAgentCoordinator.hasActiveTask }
        assertFalse(onMain { graph.deviceAgentCoordinator.approve(call.callId, true) })
        assertEquals(0, actions())
    }

    @Test fun lockRevokesThePendingAction() {
        openAndAwaitApproval()
        val call = approvals().single().call
        try {
            shell("input keyevent KEYCODE_SLEEP")
            await("Screen did not turn off") { !context.getSystemService(PowerManager::class.java).isInteractive }
            await("Screen off did not revoke the device task") { !graph.deviceAgentCoordinator.hasActiveTask }
        } finally {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
        }
        assertFalse(onMain { graph.deviceAgentCoordinator.approve(call.callId, true) })
        assertEquals(0, actions())
    }

    @Test fun disconnectRevokesThePendingAction() {
        openAndAwaitApproval()
        val call = approvals().single().call
        shell("settings delete secure enabled_accessibility_services")
        await("Device service still connected") { !graph.deviceAgentBroker.connected }
        await("Disconnected task remains active") { !graph.deviceAgentCoordinator.hasActiveTask }
        assertFalse(onMain { graph.deviceAgentCoordinator.approve(call.callId, true) })
        assertEquals(0, actions())
    }

    @Test fun enteringAProtectedListWindowStopsBeforeScrollApproval() {
        shell("run-as $fixture touch files/${PublicDeviceListActivity.SENSITIVE}")
        launchPreview()
        clickGlobal(R.string.ai_device_list_open)
        await("Protected fixture was not rejected") { events.any { it is DeviceAgentEvent.Failed } }
        assertEquals(0, actions())
        assertTrue(approvals().isEmpty())
    }

    private fun openAndAwaitApproval(): Long {
        launchPreview()
        assertEquals(null, actions())
        assertTrue(approvals().isEmpty())
        val started = SystemClock.elapsedRealtimeNanos()
        clickGlobal(R.string.ai_device_list_open)
        try {
            await("No scroll approval was shown in the public target") {
                approvals().isNotEmpty() && onMain { viewWithText(R.string.ai_device_agent_approve) != null }
            }
        } catch (failure: AssertionError) {
            report("zi_list_failure_states", events.joinToString(",") {
                if (it is DeviceAgentEvent.State) it.state.name else it.javaClass.simpleName
            })
            probePublicFixture()
            throw failure
        }
        assertEquals(fixture, onMain { graph.deviceAgentBroker.currentWindow()?.packageName })
        return SystemClock.elapsedRealtimeNanos() - started
    }

    private fun probePublicFixture() {
        val broker = graph.deviceAgentBroker
        if (graph.deviceAgentCoordinator.hasActiveTask || broker.currentWindow()?.packageName != fixture) return
        val policy = graph.deviceAgentPolicySnapshot().copy(allowScreenshots = false)
        val lease = onMain { broker.beginTask(fixture, policy, "public-list-probe") } ?: return
        try {
            var snapshot: DeviceScreenSnapshot? = null
            val done = CountDownLatch(1)
            onMain { broker.capture(lease) { _, result -> snapshot = result; done.countDown() } }
            if (done.await(2, TimeUnit.SECONDS)) {
                val frame = snapshot ?: return
                report("zi_list_failure_frame", listOf(frame.elements.size, frame.incomplete,
                    frame.elements.count { it.scrollable && it.enabled && !it.editable },
                    frame.elements.count { it.sensitive || it.password }).joinToString(","))
            }
        } finally { onMain { broker.revokeTask(lease) } }
    }

    private fun launchPreview() {
        val activity = device.startActivitySync(Intent(context, AiDeviceAgentActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AiDeviceAgentActivity
        page = activity
        await("Local list control is unavailable") { onMain {
            activity.hasWindowFocus() && activity.findViewById<View>(R.id.ai_device_list_preview).isEnabled
        } }
        onMain {
            activity.findViewById<EditText>(R.id.ai_device_target).setText(fixture)
            val preview = activity.findViewById<View>(R.id.ai_device_list_preview)
            preview.requestRectangleOnScreen(android.graphics.Rect(0, 0, preview.width, preview.height), true)
            assertTrue(preview.performClick())
        }
        await("List marker field did not become available") { onMain { marker()?.hasWindowFocus() == true } }
        onMain { checkNotNull(marker()).setText(PublicDeviceListActivity.MARKER) }
    }

    private fun marker(): EditText? =
        WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull { it.findViewById(R.id.ai_device_list_marker) }

    private fun viewWithText(res: Int): TextView? = WindowInspector.getGlobalWindowViews().asSequence()
        .flatMap(::views).filterIsInstance<TextView>().firstOrNull {
            it.isShown && it.isEnabled && it.text.toString() == context.getString(res) && it.isClickable
        }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) repeat(view.childCount) { yieldAll(views(view.getChildAt(it))) }
    }

    private fun clickGlobal(res: Int) {
        await("Action $res is missing") { onMain { viewWithText(res) != null } }
        onMain { assertTrue(checkNotNull(viewWithText(res)).performClick()) }
    }

    private fun approvals() = events.filterIsInstance<DeviceAgentEvent.ApprovalRequired>()
    private fun actions() = shell("run-as $fixture cat files/${PublicDeviceListActivity.COUNTER}").trim().toIntOrNull()
    private fun pss() = Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss

    private fun fixtureHash(): String {
        val rows = List(PublicDeviceListActivity.ROWS) { index ->
            if (index == PublicDeviceListActivity.MARKER_INDEX) PublicDeviceListActivity.MARKER else "Public list row ${index + 1}"
        }.joinToString("\n")
        return MessageDigest.getInstance("SHA-256").digest(rows.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private fun report(key: String, value: String) = device.sendStatus(2, Bundle().apply { putString(key, value) })

    private fun control(action: ((Boolean) -> Unit) -> Unit) {
        val done = CountDownLatch(1)
        var success = false
        action { success = it; done.countDown() }
        assertTrue(done.await(6, TimeUnit.SECONDS))
        assertTrue(success)
    }

    private fun await(message: String, predicate: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < end) {
            if (predicate()) return
            SystemClock.sleep(20)
        }
        assertTrue(message, predicate())
    }

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
        .bufferedReader().use { it.readText() }

    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        device.runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }

    private data class Previous(val learning: Boolean, val incognito: Boolean, val policy: dev.zeroinput.ai.api.DeviceAgentPolicy,
        val services: String?, val accessibility: Int)
}
