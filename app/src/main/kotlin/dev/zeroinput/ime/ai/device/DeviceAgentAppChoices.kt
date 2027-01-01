package dev.zeroinput.ime.ai.device

import dev.zeroinput.ime.ai.takeWholeCodePoints

import android.content.Intent
import android.content.pm.PackageManager
import dev.zeroinput.ai.api.DeviceAgentPolicy

internal data class DeviceAgentAppChoice(val label: String, val packageName: String)

/** Local launcher discovery only; no installed-app inventory is sent to the provider. */
internal object DeviceAgentAppChoices {
    private const val DISCOVERY_LIMIT = 512
    class Discovery(val apps: List<DeviceAgentAppChoice>, val truncated: Boolean)

    fun load(manager: PackageManager, policy: DeviceAgentPolicy, ownPackage: String): Discovery {
        val evaluator = DeviceAgentPolicyEvaluator(ownPackage)
        val launchers = manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val apps = launchers.asSequence().take(DISCOVERY_LIMIT)
            .filter { it.activityInfo?.exported == true && it.activityInfo.enabled }
            .distinctBy { it.activityInfo.packageName }
            .filter { evaluator.checkTarget(policy, it.activityInfo.packageName).allowed }
            .map {
                DeviceAgentAppChoice(
                    it.loadLabel(manager).toString().filterNot(Char::isISOControl).takeWholeCodePoints(96),
                    it.activityInfo.packageName,
                )
            }.sortedWith(compareBy<DeviceAgentAppChoice> { it.label }.thenBy { it.packageName }).toList()
        return Discovery(apps, launchers.size > DISCOVERY_LIMIT)
    }
}
