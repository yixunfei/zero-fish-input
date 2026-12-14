package dev.zeroinput.ime.ai

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.materialswitch.MaterialSwitch
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ai.device.DeviceAgentSettingsActivity
import dev.zeroinput.ime.ai.device.DeviceCapabilityOverview
import dev.zeroinput.userdata.AiConfiguration
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Offline fixtures exercise real package visibility and consent without granting accessibility. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class AiEnablementPlatformTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val graph get() = (context.applicationContext as ZeroInputApplication).graph

    @Test fun launcherStartsDisabledAndFollowsSaveReloadAndDisable() = withConfiguration {
        val manager = context.packageManager
        @Suppress("DEPRECATION")
        val archive = checkNotNull(manager.getPackageArchiveInfo(context.applicationInfo.sourceDir,
            PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS))
        assertFalse(checkNotNull(archive.activities)
            .single { it.name == AiAssistantLauncherActivity::class.java.name }.enabled)
        configure(AiConfiguration())
        assertFalse(launcherVisible())
        configure(AiConfiguration(enabled = true))
        assertTrue(launcherVisible())
        // Simulate a launcher override predating process recovery or an application update.
        AiAssistantLauncherEntry(context).synchronize(false)
        control { done -> graph.readAiConfiguration { done(it.isSuccess) } }
        assertTrue(launcherVisible())
        configure(AiConfiguration())
        assertFalse(launcherVisible())
        assertEquals("dev.zeroinput.ime.settings.MainActivity",
            manager.getLaunchIntentForPackage(context.packageName)?.component?.className)
    }

    @Test fun clearingDisposableAiDataHidesTheLauncher() {
        assumeTrue("Requires an explicitly disposable emulator",
            InstrumentationRegistry.getArguments().getString("aiConsentFixture") == "true")
        withConfiguration {
            configure(AiConfiguration(enabled = true))
            assertTrue(launcherVisible())
            control(graph::clearAiData)
            assertFalse(launcherVisible())
            assertFalse(checkNotNull(graph.aiConfigurationSnapshot()).enabled)
        }
    }

    @Test fun enablingAndReenablingAgentRequireFreshAcknowledgement() = withAgentSettings { page ->
        onMain { toggle(page, R.string.ai_device_agent_enable).performClick() }
        assertFalse(graph.settings.deviceAgentEnabled)
        onMain {
            assertFalse(acknowledgement().isChecked)
            assertFalse(confirm().isEnabled)
            confirm().performClick()
        }
        assertFalse(graph.settings.deviceAgentEnabled)
        onMain { toggle(page, R.string.ai_device_agent_enable).performClick() }
        tap(R.string.cancel)
        assertFalse(graph.settings.deviceAgentEnabled)
        onMain { toggle(page, R.string.ai_device_agent_enable).performClick() }
        onMain { acknowledgement().isChecked = true; confirm().performClick() }
        assertTrue(graph.settings.deviceAgentEnabled)
        assertTrue(graph.settings.deviceAgentDisclosureAccepted)
        assertFalse(graph.settings.deviceAgentStage6DisclosureAccepted)
        assertTrue(graph.settings.deviceAgentStage6Capabilities.isEmpty())
        onMain {
            toggle(page, R.string.ai_device_agent_enable).performClick()
            toggle(page, R.string.ai_device_agent_enable).performClick()
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertFalse(acknowledgement().isChecked)
            assertFalse(confirm().isEnabled)
        }
        assertFalse(graph.settings.deviceAgentEnabled)
        tap(R.string.cancel)
    }

    @Test fun longDisclosureCanBeScrolledAndConfirmedByTouch() = withAgentSettings { page ->
        onMain { toggle(page, R.string.ai_device_agent_enable).performClick() }
        instrumentation.waitForIdleSync()
        onMain {
            val acknowledgement = acknowledgement()
            var parent = acknowledgement.parent
            while (parent !is ScrollView) parent = checkNotNull(parent.parent)
            parent.scrollTo(0, parent.getChildAt(0).height)
        }
        instrumentation.waitForIdleSync()
        instrumentation.uiAutomation.waitForIdle(200, 3_000)
        touch { acknowledgement() }
        onMain { assertTrue(acknowledgement().isChecked); assertTrue(confirm().isEnabled) }
        touch { confirm() }
        assertTrue(graph.settings.deviceAgentEnabled)
    }

    @Test fun disabledAiCannotEnableDeviceAgent() = withAgentSettings { page ->
        configure(AiConfiguration())
        // Returning to the settings page must reflect the current AI gate.
        val other = instrumentation.startActivitySync(Intent(context, AiAssistantActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AiAssistantActivity
        onMain { other.finish() }
        await { page.hasWindowFocus() }
        onMain {
            assertFalse(toggle(page, R.string.ai_device_agent_enable).isEnabled)
            toggle(page, R.string.ai_device_agent_enable).performClick()
        }
        assertFalse(graph.settings.deviceAgentEnabled)
        onMain { assertFalse(all().filterIsInstance<MaterialCheckBox>().any {
            it.isShown && it.text == context.getString(R.string.ai_device_agent_disclosure)
        }) }
    }

    @Test fun changedConfigurationRevokesPendingConsent() = withAgentSettings { page ->
        onMain { toggle(page, R.string.ai_device_agent_enable).performClick(); acknowledgement().isChecked = true }
        configure(AiConfiguration(enabled = true, networkAllowed = true))
        onMain { confirm().performClick() }
        assertFalse(graph.settings.deviceAgentEnabled)
        assertFalse(graph.settings.deviceAgentDisclosureAccepted)
    }

    @Test fun leavingPageDismissesConsentAndBasicOverviewShowsNoAgentCatalog() = withAgentSettings { page ->
        lateinit var consent: MaterialCheckBox
        onMain {
            toggle(page, R.string.ai_device_agent_enable).performClick()
            consent = acknowledgement().apply { isChecked = true }
        }
        val other = instrumentation.startActivitySync(Intent(context, AiAssistantActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as AiAssistantActivity
        try {
            await { other.hasWindowFocus() && !consent.isAttachedToWindow }
            assertFalse(graph.settings.deviceAgentEnabled)
        } finally { onMain { other.finish() } }
        await { page.hasWindowFocus() }
        var dialog: AlertDialog? = null
        try {
            onMain {
                dialog = DeviceCapabilityOverview.show(page, graph.deviceAgentPolicySnapshot(), false)
                assertTrue(all().filterIsInstance<TextView>().any { it.text == context.getString(R.string.ai_basic_capabilities) })
                assertFalse(all().filterIsInstance<TextView>().any { it.text == context.getString(R.string.ai_capability_notice) })
            }
        } finally { onMain { dialog?.dismiss() } }
    }

    private fun withAgentSettings(work: (DeviceAgentSettingsActivity) -> Unit) = withConfiguration {
        val saved = graph.deviceAgentPolicySnapshot()
        var page: DeviceAgentSettingsActivity? = null
        try {
            configure(AiConfiguration(enabled = true))
            onMain {
                graph.settings.deviceAgentEnabled = false
                graph.settings.deviceAgentDisclosureAccepted = false
                graph.settings.deviceAgentStage6DisclosureAccepted = false
                graph.settings.deviceAgentStage6Capabilities = emptySet()
            }
            page = instrumentation.startActivitySync(Intent(context, DeviceAgentSettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as DeviceAgentSettingsActivity
            await { page.hasWindowFocus() }
            work(page)
        } finally {
            onMain {
                page?.finish()
                graph.settings.deviceAgentEnabled = saved.enabled
                graph.settings.deviceAgentDisclosureAccepted = saved.disclosureAccepted
                graph.settings.deviceAgentScope = saved.scope
                graph.settings.deviceAgentAllowScreenshots = saved.allowScreenshots
                graph.settings.deviceAgentStage6DisclosureAccepted = saved.stage6DisclosureAccepted
                graph.settings.deviceAgentStage6Capabilities = saved.stage6Capabilities
            }
            page?.let { await { it.isDestroyed } }
        }
    }

    private fun withConfiguration(work: () -> Unit) {
        val original = graph.aiConfiguration.read()
        try { work() } finally { configure(original) }
    }

    private fun launcherVisible(): Boolean = context.packageManager.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName), 0)
        .any { it.activityInfo.name == AiAssistantLauncherActivity::class.java.name }

    private fun configure(value: AiConfiguration) = control { graph.updateAiConfiguration(value, it) }

    private fun control(action: ((Boolean) -> Unit) -> Unit) {
        val latch = CountDownLatch(1)
        var success = false
        action { success = it; latch.countDown() }
        assertTrue(latch.await(15, TimeUnit.SECONDS))
        assertTrue(success)
        instrumentation.waitForIdleSync()
    }

    private fun toggle(page: DeviceAgentSettingsActivity, label: Int) = views(page.window.decorView)
        .filterIsInstance<MaterialSwitch>().single { it.text == context.getString(label) }

    private fun acknowledgement() = all().filterIsInstance<MaterialCheckBox>()
        .single { it.isShown && it.text == context.getString(R.string.ai_device_agent_disclosure) }

    private fun confirm() = all().filterIsInstance<TextView>()
        .single { it.isShown && it.id == android.R.id.button1 }

    private fun tap(label: Int) = onMain {
        all().filterIsInstance<TextView>().single { it.isShown && it.id == android.R.id.button2 &&
            it.text == context.getString(label) }.performClick()
    }

    private fun all() = WindowInspector.getGlobalWindowViews().flatMap(::views)
    private fun touch(target: () -> View) {
        val bounds = Rect()
        onMain {
            val view = target()
            assertTrue(view.getGlobalVisibleRect(bounds))
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            bounds.set(location[0], location[1], location[0] + view.width, location[1] + view.height)
        }
        assertFalse(bounds.isEmpty)
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                bounds.exactCenterX(), bounds.exactCenterY(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
            finally { event.recycle() }
        }
        instrumentation.waitForIdleSync()
    }
    private fun views(root: View): List<View> = listOf(root) + if (root is ViewGroup)
        (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else emptyList()
    private fun onMain(work: () -> Unit) = instrumentation.runOnMainSync(work)
    private fun await(check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            onMain { ready = check() }
            if (ready) return
            SystemClock.sleep(25)
        }
        fail("Expected foreground state did not arrive")
    }
}
