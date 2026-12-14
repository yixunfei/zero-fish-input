package dev.zeroinput.ime.ai

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/** Runs on the serial AI storage worker after configuration publication. */
internal class AiAssistantLauncherEntry(context: Context) {
    private val manager = context.packageManager
    private val component = ComponentName(context, AiAssistantLauncherActivity::class.java)

    fun synchronize(enabled: Boolean) {
        val desired = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        if (manager.getComponentEnabledSetting(component) != desired) {
            manager.setComponentEnabledSetting(component, desired, PackageManager.DONT_KILL_APP)
        }
    }
}
