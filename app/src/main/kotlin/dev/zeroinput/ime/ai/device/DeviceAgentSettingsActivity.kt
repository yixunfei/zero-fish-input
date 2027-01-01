package dev.zeroinput.ime.ai.device

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.materialswitch.MaterialSwitch
import dev.zeroinput.ai.api.DeviceApprovalMode
import dev.zeroinput.ai.api.DeviceActionCategory
import dev.zeroinput.ai.api.DeviceAgentLimits
import dev.zeroinput.ai.api.DeviceCapabilityScope
import dev.zeroinput.ai.api.DeviceStage6Capability
import dev.zeroinput.ime.R
import dev.zeroinput.ime.launchSystemPage
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ui.hasRejectedEdit
import dev.zeroinput.ime.ui.limitEditLength

/** Explicit disclosure and policy controls for the operation-capable service. */
class DeviceAgentSettingsActivity : AppCompatActivity() {
    private val graph get() = (application as ZeroInputApplication).graph
    private lateinit var enabled: MaterialSwitch
    private lateinit var disclosure: MaterialSwitch
    private lateinit var stage6Disclosure: MaterialSwitch
    private lateinit var screenshots: MaterialSwitch
    private lateinit var scope: Spinner
    private lateinit var approval: Spinner
    private lateinit var allowlistSection: LinearLayout
    private lateinit var allowlist: EditText
    private var allowlistEdited = false
    private lateinit var savePackages: MaterialButton
    private lateinit var observationHint: TextView
    private lateinit var status: TextView
    private val categoryChecks = linkedMapOf<DeviceActionCategory, MaterialCheckBox>()
    private val stage6Checks = linkedMapOf<DeviceStage6Capability, MaterialCheckBox>()
    private val stage6PermissionButtons = mutableListOf<Pair<DeviceStage6Capability, MaterialButton>>()
    private var disclosureDialog: AlertDialog? = null
    private var permissionDialog: AlertDialog? = null
    private var configurationObserver: AutoCloseable? = null
    private var availabilityObserver: AutoCloseable? = null
    private var connectionObserver: AutoCloseable? = null
    private val stage6RuntimePermissions = listOf(
        Stage6RuntimePermission(DeviceStage6Capability.CAMERA, R.string.ai_device_agent_stage6_capture, android.Manifest.permission.CAMERA),
        Stage6RuntimePermission(DeviceStage6Capability.MICROPHONE, R.string.ai_device_agent_stage6_capture, android.Manifest.permission.RECORD_AUDIO),
        Stage6RuntimePermission(DeviceStage6Capability.SMS, R.string.ai_device_agent_stage6_read, android.Manifest.permission.READ_SMS),
        Stage6RuntimePermission(DeviceStage6Capability.SMS, R.string.ai_device_agent_stage6_send, android.Manifest.permission.SEND_SMS),
        Stage6RuntimePermission(DeviceStage6Capability.TELEPHONY, R.string.ai_device_agent_stage6_read, android.Manifest.permission.READ_CALL_LOG),
        Stage6RuntimePermission(DeviceStage6Capability.TELEPHONY, R.string.ai_device_agent_stage6_call, android.Manifest.permission.CALL_PHONE),
        Stage6RuntimePermission(DeviceStage6Capability.CONTACTS, R.string.ai_device_agent_stage6_read, android.Manifest.permission.READ_CONTACTS),
        Stage6RuntimePermission(DeviceStage6Capability.CONTACTS, R.string.ai_device_agent_stage6_update, android.Manifest.permission.WRITE_CONTACTS),
        Stage6RuntimePermission(DeviceStage6Capability.CALENDAR, R.string.ai_device_agent_stage6_read, android.Manifest.permission.READ_CALENDAR),
        Stage6RuntimePermission(DeviceStage6Capability.CALENDAR, R.string.ai_device_agent_stage6_update, android.Manifest.permission.WRITE_CALENDAR),
    )
    private var rendering = false
    private val runtimePermissionRequest = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        status.setText(if (granted) R.string.ai_device_agent_stage6_permission_granted
            else R.string.ai_device_agent_stage6_permission_denied)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(32))
        }
        content.addView(TextView(this).apply { setText(R.string.ai_device_agent_title); textSize = 24f })
        content.addView(TextView(this).apply {
            setText(R.string.ai_device_agent_description)
            textSize = 16f
            setPadding(0, dp(8), 0, dp(16))
        })
        enabled = MaterialSwitch(this).apply {
            setText(R.string.ai_device_agent_enable)
            minHeight = dp(52)
            setOnCheckedChangeListener { _, checked ->
                if (!rendering) {
                    if (checked) {
                        render()
                        showDisclosureDialog()
                    } else {
                        graph.settings.deviceAgentEnabled = false
                        graph.settings.deviceAgentScope = DeviceCapabilityScope.DISABLED
                        graph.settings.deviceAgentAllowScreenshots = false
                        graph.settings.deviceAgentStage6DisclosureAccepted = false
                        graph.settings.deviceAgentStage6Capabilities = emptySet()
                    }
                    render()
                }
            }
        }
        content.addView(enabled)
        disclosure = MaterialSwitch(this).apply {
            setText(R.string.ai_device_agent_disclosure)
            minHeight = dp(64)
            setOnCheckedChangeListener { _, checked ->
                if (!rendering) {
                    if (!checked) {
                        graph.settings.deviceAgentDisclosureAccepted = false
                        graph.settings.deviceAgentEnabled = false
                        graph.settings.deviceAgentScope = DeviceCapabilityScope.DISABLED
                        graph.settings.deviceAgentAllowScreenshots = false
                        graph.settings.deviceAgentStage6DisclosureAccepted = false
                        graph.settings.deviceAgentStage6Capabilities = emptySet()
                        render()
                    } else {
                        showDisclosureDialog()
                    }
                }
            }
        }
        content.addView(disclosure)
        status = TextView(this).apply { textSize = 14f; setPadding(0, 0, 0, dp(8)) }
        content.addView(status)
        addPolicyControls(content)
        addStage6Controls(content)
        addCommands(content)
        setContentView(ScrollView(this).apply {
            addView(content)
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        })
        val refresh = { runOnUiThread { if (!isFinishing && !isDestroyed) render() } }
        configurationObserver = graph.observeAiConfiguration(refresh)
        availabilityObserver = graph.observeAiAvailability(refresh)
        render()
    }

    private fun addPolicyControls(content: LinearLayout) {
        content.addView(TextView(this).apply {
            setText(R.string.ai_device_agent_scope)
            textSize = 14f
            setPadding(0, dp(8), 0, dp(2))
        })
        scope = spinner(
            listOf(
                getString(R.string.ai_device_agent_scope_disabled),
                getString(R.string.ai_device_agent_scope_allowlist),
                getString(R.string.ai_device_agent_scope_full),
            ), dp(52), content, isScope = true,
        )
        allowlistSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(allowlistSection)
        allowlistSection.addView(TextView(this).apply {
            setText(R.string.ai_device_agent_allowlist)
            textSize = 14f
            setPadding(0, dp(8), 0, dp(2))
        })
        allowlist = EditText(this).apply {
            hint = getString(R.string.ai_device_agent_allowlist_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            minHeight = dp(52)
            maxLines = 3
            isSaveEnabled = false
            // Allow every package at maximum length, including CRLF separators.
            limitEditLength(DeviceAgentLimits.MAX_ALLOWLIST_PACKAGES * (MAX_PACKAGE_LENGTH + 2), allowlistLimitMessage())
            doAfterTextChanged { if (!rendering) allowlistEdited = true }
        }
        allowlistSection.addView(allowlist)
        savePackages = MaterialButton(this).apply {
            setText(R.string.ai_device_agent_allowlist_save)
            setOnClickListener { saveAllowlist() }
        }
        allowlistSection.addView(savePackages)
        content.addView(TextView(this).apply {
            setText(R.string.ai_device_agent_approval)
            textSize = 14f
            setPadding(0, dp(8), 0, dp(2))
        })
        approval = spinner(
            listOf(
                getString(R.string.ai_device_agent_each_action),
                getString(R.string.ai_device_agent_task_approval),
                getString(R.string.ai_device_agent_safe_auto),
            ), dp(52), content, isScope = false,
        )
        content.addView(TextView(this).apply {
            setText(R.string.ai_device_agent_categories)
            textSize = 14f
            setPadding(0, dp(12), 0, dp(2))
        })
        observationHint = TextView(this).apply { setText(R.string.ai_device_observation_required) }
        content.addView(observationHint)
        DeviceActionCategory.entries.forEach { category ->
            val check = MaterialCheckBox(this).apply {
                text = categoryLabel(category)
                minHeight = dp(48)
                setOnCheckedChangeListener { _, checked ->
                    if (!rendering && agentEnabled()) {
                        val selected = graph.settings.deviceAgentAllowedCategories.toMutableSet()
                        if (checked) selected += category else selected -= category
                        graph.settings.deviceAgentAllowedCategories = selected
                        render()
                    }
                }
            }
            categoryChecks[category] = check
            content.addView(check)
        }
        screenshots = MaterialSwitch(this).apply {
            setText(R.string.ai_device_agent_screenshots)
            minHeight = dp(52)
            setOnCheckedChangeListener { _, checked ->
                if (!rendering && agentEnabled() && deviceScreenshotsSupported()) {
                    graph.settings.deviceAgentAllowScreenshots = checked
                }
            }
        }
        content.addView(screenshots)
        content.addView(TextView(this).apply {
            setText(if (deviceScreenshotsSupported()) R.string.ai_device_agent_screenshots_help
                else R.string.ai_device_screenshots_unsupported)
            textSize = 13f
        })
    }

    private fun addStage6Controls(content: LinearLayout) {
        content.addView(TextView(this).apply {
            setText(R.string.ai_device_agent_stage6_title)
            textSize = 18f
            setPadding(0, dp(20), 0, dp(4))
        })
        content.addView(TextView(this).apply {
            setText(R.string.ai_device_agent_stage6_description)
            textSize = 14f
            setPadding(0, 0, 0, dp(6))
        })
        stage6Disclosure = MaterialSwitch(this).apply {
            setText(R.string.ai_device_agent_stage6_disclosure)
            minHeight = dp(64)
            setOnCheckedChangeListener { _, checked ->
                if (!rendering) {
                    if (checked) showDisclosureDialog(stage6 = true)
                    else {
                        graph.settings.deviceAgentStage6DisclosureAccepted = false
                        graph.settings.deviceAgentStage6Capabilities = emptySet()
                        render()
                    }
                }
            }
        }
        content.addView(stage6Disclosure)
        DeviceStage6Capability.entries.forEach { capability ->
            val check = MaterialCheckBox(this).apply {
                text = stage6Label(capability)
                minHeight = dp(48)
                setOnCheckedChangeListener { _, checked ->
                    if (!rendering) {
                        if (checked) showDisclosureDialog(stage6Capability = capability)
                        else {
                            graph.settings.deviceAgentStage6Capabilities =
                                graph.settings.deviceAgentStage6Capabilities - capability
                            render()
                        }
                    }
                }
            }
            stage6Checks[capability] = check
            content.addView(check)
        }
        fun permissionButton(capability: DeviceStage6Capability, text: String, action: () -> Unit) {
            val button = MaterialButton(this).apply {
                this.text = text
                setOnClickListener { action() }
            }
            stage6PermissionButtons += capability to button
            content.addView(button)
        }
        permissionButton(DeviceStage6Capability.NOTIFICATIONS,
            getString(R.string.ai_device_agent_stage6_notification_access), ::openNotificationAccessSettings)
        stage6RuntimePermissions.forEach { request ->
            val label = getString(R.string.ai_device_agent_stage6_request_permission, stage6Label(request.capability),
                getString(request.operationLabel))
            permissionButton(request.capability, label) { confirmStage6Permission(request) }
        }
        permissionButton(DeviceStage6Capability.SYSTEM_SETTINGS,
            getString(R.string.ai_device_agent_stage6_system_settings_access), ::openSystemWriteSettings)
    }

    private fun addCommands(content: LinearLayout) {
        content.addView(MaterialButton(this).apply {
            setText(R.string.ai_device_agent_authorize)
            setOnClickListener { explainAndOpenSettings() }
        })
        content.addView(MaterialButton(this).apply {
            setText(R.string.ai_device_agent_open_activity)
            setOnClickListener { startActivity(Intent(this@DeviceAgentSettingsActivity, AiDeviceAgentActivity::class.java)) }
        })
        content.addView(MaterialButton(this).apply {
            setText(R.string.cancel)
            setOnClickListener { finish() }
        })
    }

    override fun onStart() {
        super.onStart()
        connectionObserver = graph.deviceAgentBroker.observeConnection(::renderConnection)
    }

    override fun onStop() {
        connectionObserver?.close()
        connectionObserver = null
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        render()
        // Android may restore this activity before the settings screen has loaded the AI configuration.
        if (graph.aiConfigurationSnapshot() == null) graph.readAiConfiguration {
            runOnUiThread { if (!isFinishing && !isDestroyed) render() }
        }
    }

    private fun spinner(labels: List<String>, height: Int, parent: LinearLayout, isScope: Boolean): Spinner = Spinner(this).apply {
        adapter = ArrayAdapter(this@DeviceAgentSettingsActivity, android.R.layout.simple_spinner_dropdown_item, labels)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height)
        onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                if (rendering) return
                if (isScope) {
                    val selected = DeviceCapabilityScope.entries[position]
                    graph.settings.deviceAgentScope = selected
                    if (selected == DeviceCapabilityScope.DISABLED) {
                        graph.settings.deviceAgentEnabled = false
                        graph.settings.deviceAgentAllowScreenshots = false
                        graph.settings.deviceAgentStage6DisclosureAccepted = false
                        graph.settings.deviceAgentStage6Capabilities = emptySet()
                    }
                    render()
                }
                else graph.settings.deviceAgentApprovalMode = DeviceApprovalMode.entries[position]
            }
        }
        parent.addView(this)
    }

    private fun render() {
        rendering = true
        enabled.isChecked = graph.settings.deviceAgentEnabled
        disclosure.isChecked = graph.settings.deviceAgentDisclosureAccepted
        stage6Disclosure.isChecked = graph.settings.deviceAgentStage6DisclosureAccepted
        screenshots.isChecked = deviceScreenshotsSupported() && graph.settings.deviceAgentAllowScreenshots
        scope.setSelection(graph.settings.deviceAgentScope.ordinal)
        approval.setSelection(graph.settings.deviceAgentApprovalMode.ordinal)
        val active = agentEnabled()
        val categories = graph.settings.deviceAgentAllowedCategories
        observationHint.isVisible = active && DeviceActionCategory.OBSERVE !in categories
        categoryChecks.forEach { (category, check) ->
            check.isChecked = category in categories
            check.isEnabled = active
        }
        val stage6Capabilities = graph.settings.deviceAgentStage6Capabilities
        stage6Checks.forEach { (capability, check) ->
            check.isChecked = capability in stage6Capabilities
            check.isEnabled = active && graph.settings.deviceAgentStage6DisclosureAccepted
        }
        val aiEnabled = graph.aiConfigurationSnapshot()?.enabled == true
        val policy = if (aiEnabled) graph.deviceAgentPolicySnapshot() else null
        stage6PermissionButtons.forEach { (capability, button) ->
            button.isVisible = policy?.permitsStage6(capability) == true
        }
        enabled.isEnabled = aiEnabled || graph.settings.deviceAgentEnabled
        disclosure.isEnabled = enabled.isEnabled
        scope.isEnabled = active
        val showPackages = active && graph.settings.deviceAgentScope == DeviceCapabilityScope.ALLOWLIST
        allowlistSection.isVisible = showPackages
        allowlist.isEnabled = showPackages
        savePackages.isEnabled = showPackages
        if (!showPackages) {
            allowlistEdited = false
            allowlist.clearFocus()
            allowlist.error = null
        }
        if (!showPackages || !allowlistEdited && !allowlist.hasRejectedEdit()) {
            val saved = graph.settings.deviceAgentAllowedPackages.sorted().joinToString("\n")
            if (allowlist.hasRejectedEdit() || !saved.contentEquals(allowlist.text)) allowlist.setText(saved)
        }
        approval.isEnabled = active
        screenshots.isEnabled = active && deviceScreenshotsSupported()
        stage6Disclosure.isEnabled = active
        renderConnection()
        rendering = false
    }

    private fun renderConnection() {
        status.setText(
            if (graph.deviceAgentBroker.connected) R.string.ai_device_agent_authorized
            else R.string.ai_device_agent_not_authorized,
        )
    }

    private fun categoryLabel(category: DeviceActionCategory): String = when (category) {
        DeviceActionCategory.OBSERVE -> getString(R.string.ai_device_agent_category_observe)
        DeviceActionCategory.NAVIGATION -> getString(R.string.ai_device_agent_category_navigation)
        DeviceActionCategory.POINTER -> getString(R.string.ai_device_agent_category_pointer)
        DeviceActionCategory.TEXT_INPUT -> getString(R.string.ai_device_agent_category_text)
    }

    private fun stage6Label(capability: DeviceStage6Capability): String = when (capability) {
        DeviceStage6Capability.NOTIFICATIONS -> getString(R.string.ai_device_agent_stage6_notifications)
        DeviceStage6Capability.MEDIA -> getString(R.string.ai_device_agent_stage6_media)
        DeviceStage6Capability.SYSTEM_SETTINGS -> getString(R.string.ai_device_agent_stage6_system_settings)
        DeviceStage6Capability.CAMERA -> getString(R.string.ai_device_agent_stage6_camera)
        DeviceStage6Capability.MICROPHONE -> getString(R.string.ai_device_agent_stage6_microphone)
        DeviceStage6Capability.FILES -> getString(R.string.ai_device_agent_stage6_files)
        DeviceStage6Capability.SMS -> getString(R.string.ai_device_agent_stage6_sms)
        DeviceStage6Capability.TELEPHONY -> getString(R.string.ai_device_agent_stage6_telephony)
        DeviceStage6Capability.CONTACTS -> getString(R.string.ai_device_agent_stage6_contacts)
        DeviceStage6Capability.CALENDAR -> getString(R.string.ai_device_agent_stage6_calendar)
    }

    private fun agentEnabled() = graph.settings.deviceAgentEnabled && graph.settings.deviceAgentDisclosureAccepted

    private fun allowlistLimitMessage() = getString(R.string.ai_device_allowlist_limit,
        DeviceAgentLimits.MAX_ALLOWLIST_PACKAGES, MAX_PACKAGE_LENGTH)

    private fun saveAllowlist() {
        val required = DeviceCapabilityScope.ALLOWLIST
        if (!allowlistSection.isVisible || !agentEnabled() || scope.selectedItemPosition != required.ordinal ||
            graph.settings.deviceAgentScope != required) return
        val packages = allowlist.text.toString().split(',', '\n', '\r', ' ', '\t')
            .map(String::trim).filter(String::isNotEmpty)
        if (allowlist.hasRejectedEdit() || packages.size > DeviceAgentLimits.MAX_ALLOWLIST_PACKAGES ||
            packages.any { it.length > MAX_PACKAGE_LENGTH }) {
            allowlist.error = allowlistLimitMessage()
            return
        }
        if (packages.any { !it.matches(PACKAGE_NAME) }) {
            allowlist.error = getString(R.string.ai_device_agent_allowlist_invalid)
            return
        }
        graph.settings.deviceAgentAllowedPackages = packages.toSet()
        allowlistEdited = false
        allowlist.error = null
        render()
    }

    private fun explainAndOpenSettings() {
        showDisclosureDialog(openSystemSettings = true)
    }

    private fun showDisclosureDialog(
        openSystemSettings: Boolean = false,
        stage6: Boolean = false,
        stage6Capability: DeviceStage6Capability? = null,
    ) {
        disclosureDialog?.dismiss()
        val configuration = graph.aiConfigurationSnapshot()
        if (configuration?.enabled != true) { render(); return }
        val generation = graph.aiDataGeneration.current()
        val density = resources.displayMetrics.density
        val capabilityDisclosure = stage6Capability != null
        val acknowledgement = MaterialCheckBox(this).apply {
            setText(if (stage6 || capabilityDisclosure) R.string.ai_device_agent_stage6_disclosure
            else R.string.ai_device_agent_disclosure)
            isChecked = false
            minHeight = (56 * density).toInt()
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(when {
                stage6Capability != null -> stage6Label(stage6Capability)
                stage6 -> getString(R.string.ai_device_agent_stage6_title)
                else -> getString(R.string.ai_device_agent_title)
            })
            .setView(disclosureContent(acknowledgement, stage6, stage6Capability))
            .setNegativeButton(R.string.cancel) { _, _ -> render() }
            .setPositiveButton(when {
                openSystemSettings -> R.string.ai_device_agent_authorize
                stage6 || capabilityDisclosure -> R.string.ai_device_agent_stage6_confirm
                else -> R.string.ai_device_agent_enable
            }, null)
            .create()
        dialog.setOnShowListener {
            val positiveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            DeviceAgentDisclosureAcknowledgement.bind(acknowledgement, positiveButton)
            positiveButton.filterTouchesWhenObscured = true
            positiveButton.setOnClickListener {
                if (!acknowledgement.isChecked || isFinishing || isDestroyed ||
                    !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) ||
                    graph.aiConfigurationSnapshot() != configuration || !graph.aiDataGeneration.isCurrent(generation)) {
                    dialog.dismiss()
                    return@setOnClickListener
                }
                if (((stage6 || capabilityDisclosure) &&
                    (!graph.settings.deviceAgentEnabled || !graph.settings.deviceAgentDisclosureAccepted)) ||
                    (capabilityDisclosure && !graph.settings.deviceAgentStage6DisclosureAccepted)) {
                    dialog.dismiss()
                    return@setOnClickListener
                }
                if (stage6Capability != null) {
                    graph.settings.deviceAgentStage6Capabilities =
                        graph.settings.deviceAgentStage6Capabilities + stage6Capability
                } else if (stage6) {
                    graph.settings.deviceAgentStage6DisclosureAccepted = true
                } else {
                    graph.settings.deviceAgentDisclosureAccepted = true
                    graph.settings.deviceAgentEnabled = true
                    if (graph.settings.deviceAgentScope == DeviceCapabilityScope.DISABLED) {
                        graph.settings.deviceAgentScope = DeviceCapabilityScope.FULL_SUPPORT
                    }
                }
                dialog.dismiss()
                render()
                if (openSystemSettings) openSystemPage(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            }
        }
        dialog.setOnDismissListener {
            if (disclosureDialog === dialog) {
                disclosureDialog = null
                if (!isFinishing && !isDestroyed && ::status.isInitialized) render()
            }
        }
        disclosureDialog = dialog
        dialog.show()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun disclosureContent(
        acknowledgement: MaterialCheckBox,
        stage6: Boolean,
        stage6Capability: DeviceStage6Capability?,
    ): ScrollView {
        val density = resources.displayMetrics.density
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (20 * density).toInt()
            setPadding(padding, 0, padding, 0)
            addView(TextView(this@DeviceAgentSettingsActivity).apply {
                text = when {
                    stage6Capability != null -> getString(
                        R.string.ai_device_agent_stage6_capability_disclosure,
                        stage6Label(stage6Capability),
                    )
                    stage6 -> getString(R.string.ai_device_agent_stage6_description)
                    else -> getString(R.string.ai_device_agent_description)
                }
                textSize = 15f
            })
            addView(acknowledgement)
        }
        return ScrollView(this).apply { addView(content) }
    }

    override fun onPause() {
        disclosureDialog?.dismiss()
        permissionDialog?.dismiss()
        permissionDialog = null
        super.onPause()
    }

    override fun onDestroy() {
        configurationObserver?.close()
        availabilityObserver?.close()
        configurationObserver = null
        availabilityObserver = null
        disclosureDialog?.dismiss()
        disclosureDialog = null
        super.onDestroy()
    }

    private fun openNotificationAccessSettings() {
        if (!stage6Ready(DeviceStage6Capability.NOTIFICATIONS)) return
        openSystemPage(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    }

    private fun confirmStage6Permission(request: Stage6RuntimePermission) {
        val configuration = graph.aiConfigurationSnapshot() ?: return
        val label = stage6Label(request.capability)
        val message = getString(R.string.agent_permission_confirm, label, getString(request.operationLabel))
        permissionDialog?.dismiss()
        permissionDialog = confirmAgentPermission(this, label, message,
            eligible = { graph.aiConfigurationSnapshot() === configuration && stage6Ready(request.capability) &&
                !isFinishing && !isDestroyed },
            granted = { ContextCompat.checkSelfPermission(this, request.permission) == android.content.pm.PackageManager.PERMISSION_GRANTED },
            alreadyGranted = { status.setText(R.string.ai_device_agent_stage6_permission_granted) },
            request = { launchSystemPage { runtimePermissionRequest.launch(request.permission) } })
    }

    private fun openSystemWriteSettings() {
        if (!stage6Ready(DeviceStage6Capability.SYSTEM_SETTINGS)) return
        val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, "package:$packageName".toUri())
        launchSystemPage { startActivity(intent) }
    }

    private fun stage6Ready(capability: DeviceStage6Capability): Boolean =
        graph.aiConfigurationSnapshot()?.enabled == true && graph.deviceAgentPolicySnapshot().permitsStage6(capability)

    private fun openSystemPage(action: String) {
        launchSystemPage { startActivity(Intent(action)) }
    }

    private data class Stage6RuntimePermission(
        val capability: DeviceStage6Capability,
        val operationLabel: Int,
        val permission: String,
    )

    private companion object {
        const val MAX_PACKAGE_LENGTH = 255
        val PACKAGE_NAME = Regex("[A-Za-z0-9_][A-Za-z0-9_.]*")
    }
}
