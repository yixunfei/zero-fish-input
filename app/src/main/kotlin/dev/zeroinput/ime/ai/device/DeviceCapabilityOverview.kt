package dev.zeroinput.ime.ai.device

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ai.api.*
import dev.zeroinput.ime.R

/** Writes that locate an existing record or calendar also require read access. */
internal fun recordPermissions(capability: DeviceStage6Capability, operation: DeviceStage6Operation): List<String> {
    val (read, write) = when (capability) {
        DeviceStage6Capability.CONTACTS -> Manifest.permission.READ_CONTACTS to Manifest.permission.WRITE_CONTACTS
        DeviceStage6Capability.CALENDAR -> Manifest.permission.READ_CALENDAR to Manifest.permission.WRITE_CALENDAR
        else -> return emptyList()
    }
    return when {
        operation == DeviceStage6Operation.READ -> listOf(read)
        capability == DeviceStage6Capability.CONTACTS && operation == DeviceStage6Operation.CREATE -> listOf(write)
        else -> listOf(read, write)
    }
}

/** A read-only projection of current gates; viewing this list never requests a grant. */
internal object DeviceCapabilityOverview {
    enum class Availability { DISABLED, PERMISSION_REQUIRED, UNSUPPORTED, READY }

    fun availability(enabled: Boolean, supported: Boolean, permission: Boolean): Availability = when {
        !supported -> Availability.UNSUPPORTED
        !enabled -> Availability.DISABLED
        !permission -> Availability.PERMISSION_REQUIRED
        else -> Availability.READY
    }

    fun show(context: Context, policy: DeviceAgentPolicy, connected: Boolean,
        media: DeviceModelMedia = DeviceModelMedia()): AlertDialog {
        val text = DeviceAgentDescriptions(context)
        val rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (android.os.Build.VERSION.SDK_INT >= 30) importantForContentCapture = android.view.View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, 0, pad, pad)
        }
        fun row(title: String, state: Availability? = null) {
            rows.addView(TextView(context).apply {
                this.text = if (state == null) title else context.getString(R.string.ai_capability_row, title, context.getString(label(state)))
                textSize = if (state == null) 16f else 14f
                setPadding(0, 12, 0, 12)
                isSaveEnabled = false
            })
        }
        if (!policy.enabled || !policy.disclosureAccepted || policy.scope == DeviceCapabilityScope.DISABLED) {
            row(context.getString(R.string.ai_basic_capabilities))
            return MaterialAlertDialogBuilder(context).setTitle(R.string.ai_capabilities)
                .setView(ScrollView(context).apply { addView(rows) })
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.ai_device_agent_settings) { _, _ ->
                    context.startActivity(Intent(context, DeviceAgentSettingsActivity::class.java))
                }.create().also { it.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE); it.show() }
        }
        row(context.getString(R.string.ai_capability_notice))
        DeviceActionCatalog.definitions.groupBy { it.category }.forEach { (category, tools) ->
            row(text.category(category))
            tools.forEach { tool ->
                row(text.actionName(tool.name), availability(policy.enabled && policy.disclosureAccepted &&
                    policy.scope != DeviceCapabilityScope.DISABLED && category in policy.allowedCategories, true, connected))
            }
        }
        DeviceStage6ToolCatalog.entries.groupBy { it.capability }.forEach { (capability, entries) ->
            row(text.stage6Capability(capability))
            entries.forEach { entry ->
                val title = text.stage6Operation(capability, entry.operation)
                val enabled = policy.permitsStage6(capability)
                val missing = recordPermissions(capability, entry.operation).filter {
                    ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
                }
                val reason = when {
                    !enabled -> null
                    !media.supports(capability) -> R.string.ai_device_model_unsupported
                    missing.size == 2 -> R.string.ai_device_missing_both
                    missing.firstOrNull() in listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR) ->
                        R.string.ai_device_missing_read
                    missing.isNotEmpty() -> R.string.ai_device_missing_write
                    else -> null
                }
                if (reason != null) row(context.getString(R.string.ai_capability_row, title, context.getString(reason)))
                else row(title, availability(enabled, supported(context, capability),
                    connected && permitted(context, capability, entry.operation)))
            }
        }
        return MaterialAlertDialogBuilder(context).setTitle(R.string.ai_capabilities)
            .setView(ScrollView(context).apply { addView(rows) })
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ai_device_agent_activity_open_settings) { _, _ ->
                context.startActivity(Intent(context, DeviceAgentSettingsActivity::class.java))
            }.create().also { it.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE); it.show() }
    }

    private fun label(state: Availability) = when (state) {
        Availability.DISABLED -> R.string.ai_capability_disabled
        Availability.PERMISSION_REQUIRED -> R.string.ai_capability_permission
        Availability.UNSUPPORTED -> R.string.ai_capability_unsupported
        Availability.READY -> R.string.ai_capability_ready
    }

    fun sensorAvailable(context: Context, capability: DeviceStage6Capability): Boolean =
        supported(context, capability) && permitted(context, capability, DeviceStage6Operation.CAPTURE)

    private fun supported(context: Context, capability: DeviceStage6Capability): Boolean {
        val feature = when (capability) {
            DeviceStage6Capability.CAMERA -> PackageManager.FEATURE_CAMERA_ANY
            DeviceStage6Capability.MICROPHONE -> PackageManager.FEATURE_MICROPHONE
            DeviceStage6Capability.SMS, DeviceStage6Capability.TELEPHONY -> PackageManager.FEATURE_TELEPHONY
            else -> return true
        }
        return context.packageManager.hasSystemFeature(feature)
    }

    private fun permitted(context: Context, capability: DeviceStage6Capability, operation: DeviceStage6Operation): Boolean {
        val read = operation == DeviceStage6Operation.READ
        val permission = when (capability) {
            DeviceStage6Capability.CAMERA -> Manifest.permission.CAMERA
            DeviceStage6Capability.MICROPHONE -> Manifest.permission.RECORD_AUDIO
            DeviceStage6Capability.SMS -> if (read) Manifest.permission.READ_SMS else Manifest.permission.SEND_SMS
            DeviceStage6Capability.TELEPHONY -> if (read) Manifest.permission.READ_CALL_LOG else Manifest.permission.CALL_PHONE
            DeviceStage6Capability.CONTACTS, DeviceStage6Capability.CALENDAR -> return true // checked per operation above
            DeviceStage6Capability.NOTIFICATIONS -> return DeviceStage6NotificationListenerService.connected
            DeviceStage6Capability.SYSTEM_SETTINGS -> return read || Settings.System.canWrite(context)
            DeviceStage6Capability.FILES, DeviceStage6Capability.MEDIA -> return true
        }
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
}
