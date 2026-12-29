package dev.zeroinput.ime.ai.device

import android.app.Activity
import android.os.Build
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.materialswitch.MaterialSwitch
import dev.zeroinput.ai.api.DeviceActionCall
import dev.zeroinput.ai.api.DeviceActionCategory
import dev.zeroinput.ai.api.DeviceCapabilityScope
import dev.zeroinput.ai.api.DeviceScreenSnapshot
import dev.zeroinput.ai.api.DeviceStage6Capability
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ai.AiConfigurationState
import dev.zeroinput.ime.ai.page.PageReferenceSettingsActivity
import dev.zeroinput.ime.ai.page.PageTextSource
import dev.zeroinput.userdata.AiConfiguration
import dev.zeroinput.userdata.AiProviderProfile
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class DeviceAgentReadinessTest {
    private val graph get() = (RuntimeEnvironment.getApplication() as ZeroInputApplication).graph
    private val configuration = AiConfiguration(enabled = true, networkAllowed = true, selectedProviderId = "fixture",
        providers = listOf(AiProviderProfile("fixture", "Fixture", "https://example.invalid", "", listOf("test"),
            "test", imageModels = setOf("test"), keyConfigured = true)))
    private val state get() = graph.javaClass.getDeclaredField("aiConfigurationState").apply {
        isAccessible = true
    }.get(graph) as AiConfigurationState

    @Before fun enableWithoutGrantingCategories() {
        graph.aiPersistenceExecutor.submit {}.get(5, TimeUnit.SECONDS)
        assertTrue(state.publish(state.revoke(), configuration, explicitControl = true))
        graph.settings.apply {
            deviceAgentDisclosureAccepted = true
            deviceAgentEnabled = true
            deviceAgentScope = DeviceCapabilityScope.FULL_SUPPORT
        }
    }

    @Test fun observationIsAnExplicitIndependentChoiceEvenForExistingSubsets() {
        page<DeviceAgentSettingsActivity> {
            val observe = label(R.string.ai_device_agent_category_observe) as MaterialCheckBox
            val pointer = label(R.string.ai_device_agent_category_pointer) as MaterialCheckBox
            assertTrue(graph.settings.deviceAgentAllowedCategories.isEmpty())
            assertFalse(observe.isChecked)
            assertTrue(observe.isEnabled)
            observe.performClick()
            assertEquals(setOf(DeviceActionCategory.OBSERVE), graph.settings.deviceAgentAllowedCategories)
            observe.performClick()
            pointer.performClick()
            assertEquals(setOf(DeviceActionCategory.POINTER), graph.settings.deviceAgentAllowedCategories)
        }
        page<DeviceAgentSettingsActivity> {
            assertFalse((label(R.string.ai_device_agent_category_observe) as MaterialCheckBox).isChecked)
            assertTrue((label(R.string.ai_device_agent_category_pointer) as MaterialCheckBox).isChecked)
        }
    }

    @Test fun connectionAloneCannotMakeTasksReadyAndReconnectingRemovesTheOldHint() {
        graph.settings.deviceAgentAllowedCategories = setOf(DeviceActionCategory.OBSERVE)
        val controller = Robolectric.buildActivity(AiDeviceAgentActivity::class.java).setup()
        val page = controller.get()
        val start = page.findViewById<View>(R.id.ai_device_start)
        try {
            assertTrue(page.label(R.string.ai_device_agent_not_authorized).isShown)
            graph.deviceAgentBroker.attach(Connected).use {
                idle()
                assertTrue(start.isEnabled)
                assertTrue(page.shows(R.string.ai_device_agent_activity_ready))
            }
            idle()
            assertFalse(start.isEnabled)
            assertTrue(page.shows(R.string.ai_device_agent_not_authorized))
            graph.deviceAgentBroker.attach(Connected).use {
                idle()
                assertTrue(page.label(R.string.ai_device_agent_activity_ready).isShown)
                assertTrue(start.isEnabled)
                assertFalse(page.shows(R.string.ai_device_agent_not_authorized))
                graph.settings.deviceAgentAllowedCategories = setOf(DeviceActionCategory.POINTER)
                idle()
                assertTrue(page.shows(R.string.ai_device_observation_required))
                assertFalse(start.isEnabled)
                assertTrue(state.publish(state.revoke(), configuration.copy(networkAllowed = false), explicitControl = true))
                controller.pause().resume()
                assertTrue(page.shows(R.string.ai_assistant_network_disabled))
                assertFalse(page.shows(R.string.ai_device_agent_activity_ready))
                assertFalse(start.isEnabled)
            }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun serviceSettingsFollowOnlyTheirOwnConnectionWithoutAnActivityRestart() {
        page<DeviceAgentSettingsActivity> {
            assertTrue(shows(R.string.ai_device_agent_not_authorized))
            graph.deviceAgentBroker.attach(Connected).use {
                idle()
                assertTrue(shows(R.string.ai_device_agent_authorized))
            }
            idle()
            assertTrue(shows(R.string.ai_device_agent_not_authorized))
        }
        page<PageReferenceSettingsActivity> {
            assertTrue(shows(R.string.ai_page_not_authorized))
            graph.pageReferences.attach(PageTextSource { _, _ -> error("Unexpected page capture") }).use {
                idle()
                assertTrue(shows(R.string.ai_page_authorized))
            }
            idle()
            assertTrue(shows(R.string.ai_page_not_authorized))
        }
    }

    @Test fun manualTargetOutsideTheAllowlistNeverWaitsForTheForegroundApp() {
        graph.settings.apply {
            deviceAgentAllowedCategories = setOf(DeviceActionCategory.OBSERVE, DeviceActionCategory.POINTER)
            deviceAgentScope = DeviceCapabilityScope.ALLOWLIST
            deviceAgentAllowedPackages = setOf("public.allowed")
        }
        graph.deviceAgentBroker.attach(Connected).use {
            for (id in listOf(R.id.ai_device_start, R.id.ai_device_list_preview)) {
                val controller = Robolectric.buildActivity(AiDeviceAgentActivity::class.java).setup().windowFocusChanged(true)
                val page = controller.get()
                try {
                    idle()
                    page.findViewById<EditText>(R.id.ai_device_target).setText("public.denied")
                    page.findViewById<EditText>(R.id.ai_device_task).setText("Fixture")
                    val action = page.findViewById<View>(id)
                    assertTrue(action.isEnabled)
                    action.performClick()
                    idle()
                    assertTrue(page.shows(R.string.ai_device_target_not_allowed))
                    assertFalse(page.shows(R.string.ai_device_agent_activity_target_not_ready))
                    assertNull(shadowOf(page).nextStartedActivity)
                    assertFalse(graph.deviceAgentCoordinator.hasActiveTask)
                } finally { controller.pause().stop().destroy() }
            }
        }
    }

    @Test fun firstPublicationOnTheStorageWorkerRefreshesAnAlreadyResumedPageAndDetachesOnDestroy() {
        val token = state.revoke()
        @Suppress("UNCHECKED_CAST")
        val listeners = graph.javaClass.getDeclaredField("aiAvailabilityListeners").apply {
            isAccessible = true
        }.get(graph) as List<() -> Unit>
        val previous = listeners.size
        graph.settings.deviceAgentAllowedCategories = setOf(DeviceActionCategory.OBSERVE)
        graph.deviceAgentBroker.attach(Connected).use {
            page<AiDeviceAgentActivity> {
                val start = findViewById<View>(R.id.ai_device_start)
                assertTrue(shows(R.string.ai_assistant_configuration_loading))
                assertFalse(start.isEnabled)
                graph.aiPersistenceExecutor.submit {
                    check(state.publish(token, configuration, explicitControl = true))
                    listeners.forEach { it() }
                }.get(5, TimeUnit.SECONDS)
                idle()
                assertFalse(shows(R.string.ai_assistant_configuration_loading))
                assertTrue(start.isEnabled)
                assertTrue(shows(R.string.ai_device_agent_activity_ready))
            }
        }
        assertEquals(previous, listeners.size)
    }

    @Test @Config(sdk = [28, 36])
    fun screenshotSettingsTaskAndApprovalAgreeWithThePlatformEvenWithASavedOptIn() {
        assertFalse(deviceScreenshotsSupported(29))
        assertTrue(deviceScreenshotsSupported(30))
        val supported = Build.VERSION.SDK_INT >= 30
        graph.settings.deviceAgentAllowScreenshots = true
        page<DeviceAgentSettingsActivity> {
            val toggle = label(R.string.ai_device_agent_screenshots) as MaterialSwitch
            assertEquals(supported, toggle.isEnabled)
            assertEquals(supported, toggle.isChecked)
            assertEquals(!supported, shows(R.string.ai_device_screenshots_unsupported))
        }
        page<AiDeviceAgentActivity> {
            label(R.string.ai_task_options).performClick()
            val toggle = label(R.string.ai_device_agent_activity_screenshot_confirm) as MaterialSwitch
            assertEquals(supported, toggle.isEnabled)
            assertFalse(toggle.isChecked)
            assertEquals(!supported, shows(R.string.ai_device_screenshots_unsupported))
            val policy = graph.deviceAgentPolicySnapshot()
            val text = DeviceAgentDescriptions(this)
            val message = text.task("Fixture", "public.fixture", policy)
            assertEquals(supported, message != text.task("Fixture", "public.fixture", policy.copy(allowScreenshots = false)))
        }
    }

    @Test fun specialSettingsActionsOnlyAppearForTheirOwnGrantAndRecheckBeforeLaunch() {
        graph.settings.deviceAgentStage6DisclosureAccepted = true
        page<DeviceAgentSettingsActivity> {
            assertFalse(shows(R.string.ai_device_agent_stage6_notification_access))
            assertFalse(shows(R.string.ai_device_agent_stage6_system_settings_access))
        }
        for ((capability, command) in listOf(
            DeviceStage6Capability.NOTIFICATIONS to R.string.ai_device_agent_stage6_notification_access,
            DeviceStage6Capability.SYSTEM_SETTINGS to R.string.ai_device_agent_stage6_system_settings_access,
        )) {
            graph.settings.deviceAgentStage6Capabilities = setOf(capability)
            page<DeviceAgentSettingsActivity> {
                val button = label(command)
                assertTrue(button.isShown)
                graph.settings.deviceAgentStage6Capabilities = emptySet()
                button.performClick()
                assertNull(shadowOf(this).nextStartedActivity)
            }
        }
    }

    @Test fun hiddenAllowlistCannotSaveItsDraftAndReturningRestoresTheStoredValue() {
        graph.settings.deviceAgentScope = DeviceCapabilityScope.ALLOWLIST
        graph.settings.deviceAgentAllowedPackages = setOf("public.original")
        page<DeviceAgentSettingsActivity> {
            val scope = window.decorView.descendants().filterIsInstance<Spinner>().first()
            val input = window.decorView.descendants().filterIsInstance<EditText>().single()
            val save = label(R.string.ai_device_agent_allowlist_save)
            val title = label(R.string.ai_device_agent_allowlist)
            input.requestFocus()
            input.setText("public.hidden")
            scope.setSelection(DeviceCapabilityScope.FULL_SUPPORT.ordinal)
            idle()
            assertFalse(title.isShown || input.isShown || save.isShown)
            save.performClick()
            assertEquals(setOf("public.original"), graph.settings.deviceAgentAllowedPackages)
            scope.setSelection(DeviceCapabilityScope.ALLOWLIST.ordinal)
            idle()
            assertTrue(title.isShown && input.isShown && save.isShown)
            assertEquals("public.original", input.text.toString())
            input.setText("public.new")
            graph.settings.deviceAgentEnabled = false
            save.performClick()
            assertEquals(setOf("public.original"), graph.settings.deviceAgentAllowedPackages)
        }
    }

    private object Connected : DeviceAgentAccessibilityPort {
        override fun currentWindow(): DeviceWindowIdentity? = null
        override fun unlocked() = true
        override fun snapshot(includeScreenshot: Boolean, current: () -> Boolean): Nothing = error("Unexpected read")
        override fun perform(call: DeviceActionCall, snapshot: DeviceScreenSnapshot, current: () -> Boolean): Nothing =
            error("Unexpected action")
        override fun presentApproval(title: String, details: String, decide: (Boolean) -> Unit) = error("Unexpected prompt")
        override fun showStatus(message: String) = Unit
        override fun clearOverlay() = Unit
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private inline fun <reified T : Activity> page(test: T.() -> Unit) {
        val page = Robolectric.buildActivity(T::class.java).setup()
        try { idle(); page.get().test() } finally { page.pause().stop().destroy() }
    }
    private fun Activity.label(id: Int) = window.decorView.descendants().filterIsInstance<TextView>()
        .single { it.text.toString() == getString(id) }
    private fun Activity.shows(id: Int) = window.decorView.descendants().filterIsInstance<TextView>()
        .any { it.isShown && it.text.toString() == getString(id) }
    private fun View.descendants(): List<View> = listOf(this) + if (this is ViewGroup)
        (0 until childCount).flatMap { getChildAt(it).descendants() } else emptyList()
}
