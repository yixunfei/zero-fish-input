package dev.zeroinput.ime.ai

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class AiAssistantLauncherEntryTest {
    @Test fun visibilityTracksEnableDisableAndRepeatedSynchronization() {
        val context = RuntimeEnvironment.getApplication()
        val entry = AiAssistantLauncherEntry(context)
        val component = ComponentName(context, AiAssistantLauncherActivity::class.java)
        val manager = context.packageManager
        entry.synchronize(false)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, manager.getComponentEnabledSetting(component))
        entry.synchronize(true)
        entry.synchronize(true)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, manager.getComponentEnabledSetting(component))
        entry.synchronize(false)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, manager.getComponentEnabledSetting(component))
    }
}
