package dev.zeroinput.ime.ai.device

import dev.zeroinput.ime.ai.takeWholeCodePoints

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import androidx.core.view.isGone
import androidx.core.widget.doAfterTextChanged
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ai.api.DeviceAgentEvent
import dev.zeroinput.ai.api.DeviceAgentLimits
import dev.zeroinput.ai.api.DeviceAgentPolicy
import dev.zeroinput.ai.api.AiRequestHandle
import dev.zeroinput.ai.api.DeviceActionCategory
import dev.zeroinput.ai.api.DeviceStage6Capability
import dev.zeroinput.ime.R
import dev.zeroinput.ime.launchSystemPage
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ai.LocalWorkbenchField
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.ime.ui.limitAiDraft
import dev.zeroinput.userdata.AiConfiguration
import java.lang.ref.WeakReference
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException

/**
 * Standalone task surface. The activity only owns user input and rendering;
 * the process coordinator owns the task and survives configuration changes.
 */
class AiDeviceAgentActivity : AppCompatActivity() {
    private val graph get() = (application as ZeroInputApplication).graph
    private val modelMedia get() = DeviceModelMedia.from(graph.aiConfigurationSnapshot()?.activeProvider())
    private lateinit var targetPackage: EditText
    private lateinit var task: EditText
    private lateinit var screenshots: MaterialSwitch
    private lateinit var attachmentButton: MaterialButton
    private lateinit var removeAttachmentButton: MaterialButton
    private lateinit var attachmentStatus: TextView
    private lateinit var options: LinearLayout
    private lateinit var start: MaterialButton
    private lateinit var stop: MaterialButton
    private lateinit var status: TextView
    private lateinit var readiness: TextView
    private lateinit var timeline: DeviceTaskTimelineView
    private lateinit var dock: LinearLayout
    private lateinit var examples: MaterialButton
    private lateinit var listWorkflow: MaterialButton
    private var listTargetChosen = false
    private var listDialog: androidx.appcompat.app.AlertDialog? = null
    private var capabilityDialog: androidx.appcompat.app.AlertDialog? = null
    private var observer: AutoCloseable? = null
    private var settingsObserver: AutoCloseable? = null
    private var configurationObserver: AutoCloseable? = null
    private var availabilityObserver: AutoCloseable? = null
    private var connectionObserver: AutoCloseable? = null
    private var appDialog: androidx.appcompat.app.AlertDialog? = null
    private lateinit var chooseApp: MaterialButton
    private var rendering = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingStart: PendingStart? = null
    private var taskHandle: AiRequestHandle? = null
    private var launchingTarget = false
    private var leftForTarget = false
    private var selectedDocument: SelectedDocument? = null
    private var readSignal: DeviceStage6Cancellation? = null
    private var attachmentRead: Future<*>? = null
    private val attachmentDeadline = Runnable {
        if (readSignal != null) rejectAttachment(R.string.ai_device_agent_attachment_timeout)
    }
    private var dataGeneration = 0L
    private val pendingStarter = Runnable { tryStartPending() }
    private var attachmentRejected = false
    private val attachmentPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || isFinishing || isDestroyed) return@registerForActivityResult
        // Returning no URI keeps the previous choice. A replacement immediately retires it.
        clearSelectedAttachment()
        val policy = graph.deviceAgentPolicySnapshot()
        val media = modelMedia
        if (DeviceAttachmentTypes.allowed(policy, media).isEmpty()) {
            rejectAttachment(if (policy.permitsStage6(DeviceStage6Capability.MEDIA)) R.string.ai_device_media_unavailable
                else R.string.ai_device_agent_attachment_disabled)
            return@registerForActivityResult
        }
        if (!DeviceAttachmentTypes.validTarget(uri.toString())) {
            rejectAttachment(R.string.ai_device_agent_attachment_target_invalid)
            return@registerForActivityResult
        }
        val generation = dataGeneration
        val signal = DeviceStage6Cancellation(graph.aiCancellationExecutor).also { readSignal = it }
        val resolver = applicationContext.contentResolver
        val dispatcher = mainHandler
        attachmentStatus.setText(R.string.ai_device_agent_attachment_checking)
        renderReadyState()
        val owner = WeakReference(this)
        if (!dispatcher.postDelayed(attachmentDeadline, ATTACHMENT_CHECK_TIMEOUT_MS)) {
            rejectAttachment(R.string.ai_device_agent_attachment_interrupted)
            return@registerForActivityResult
        }
        try {
            // getType has no cancellation API. Keep this worker separate from app selection and task execution.
            attachmentRead = graph.deviceAttachmentExecutor.submit {
                val result = runCatching { Companion.inspectSelectedDocument(resolver, uri, signal, policy, media) }
                dispatcher.post {
                    val activity = owner.get()
                    if (activity != null && activity.dataGeneration == generation && activity.readSignal === signal &&
                        !activity.isFinishing && !activity.isDestroyed) {
                        activity.acceptAttachment(result)
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            rejectAttachment(R.string.ai_attachment_failed)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dataGeneration++
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        taskHandle = lastCustomNonConfigurationInstance as? AiRequestHandle
        buildScreen()
        observer = graph.deviceAgentCoordinator.observeTimeline { event, newTask ->
            runOnUiThread { if (!isFinishing && !isDestroyed) renderEvent(event, newTask) }
        }
        settingsObserver = graph.settings.addChangeListener {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                cancelPending(R.string.ai_device_launch_expired)
                appDialog?.dismiss()
                listDialog?.dismiss()
                capabilityDialog?.dismiss()
                timeline.clear()
                if (readSignal != null) {
                    rejectAttachment(R.string.ai_device_agent_attachment_interrupted)
                } else if (selectedDocument != null && selectedAttachmentCapability(graph.deviceAgentPolicySnapshot()) == null) {
                    rejectAttachment(deniedMessage(selectedDocument?.mimeType, modelMedia))
                } else {
                    cancelSelectionRead()
                    renderReadyState()
                }
            }
        }
        configurationObserver = graph.observeAiConfiguration {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                listDialog?.dismiss()
                cancelPending(R.string.ai_device_launch_expired)
                renderReadyState()
            }
        }
        availabilityObserver = graph.observeAiAvailability {
            runOnUiThread { if (!isFinishing && !isDestroyed) renderReadyState() }
        }
        renderReadyState()
    }

    private fun buildScreen() {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(32))
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            }
        }
        content.addView(TextView(this).apply {
            setText(R.string.ai_device_agent_activity_title)
            textSize = 24f
        })
        content.addView(TextView(this).apply {
            setText(R.string.ai_device_agent_activity_description)
            textSize = 14f
            setPadding(0, dp(8), 0, dp(14))
        })

        targetPackage = EditText(this).apply {
            id = R.id.ai_device_target
            hint = getString(R.string.ai_device_agent_target_package_hint)
            inputType = InputType.TYPE_CLASS_TEXT
            filters = arrayOf(InputFilter.LengthFilter(255))
            setSingleLine(true)
            isSaveEnabled = false
            setText(intent.getStringExtra(EXTRA_TARGET_PACKAGE)
                ?: graph.deviceAgentBroker.currentWindow()?.packageName.orEmpty())
        }
        targetPackage.visibility = View.GONE
        chooseApp = button(R.string.ai_device_choose_app) { chooseTargetApp() }
        if (targetPackage.text.isNotBlank()) chooseApp.text = targetPackage.text.toString()
        targetPackage.doAfterTextChanged {
            listTargetChosen = !it.isNullOrBlank()
            chooseApp.text = it?.toString()?.ifBlank { getString(R.string.ai_device_choose_app) }
        }
        content.addView(chooseApp)
        content.addView(button(R.string.ai_target_manual) {
            targetPackage.isGone = !targetPackage.isGone
        })
        content.addView(targetPackage)
        listWorkflow = button(R.string.ai_device_list_workflow) { reviewListWorkflow() }.apply {
            id = R.id.ai_device_list_preview
        }
        content.addView(listWorkflow)
        content.addView(TextView(this).apply {
            setText(R.string.ai_device_agent_activity_task)
            textSize = 14f
            setPadding(0, dp(12), 0, 0)
        })
        task = EditText(this).apply {
            id = R.id.ai_device_task
            hint = getString(R.string.ai_device_agent_task_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            limitAiDraft(DeviceAgentLimits.MAX_TASK_CHARS)
            minLines = 3
            maxLines = 7
            isSaveEnabled = false
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        content.addView(task)
        examples = button(R.string.ai_task_examples) { showExamples() }
        content.addView(examples)
        dock = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(12), 0, dp(12), 0) }
        buildTaskControls(content)
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ScrollView(this@AiDeviceAgentActivity).apply { addView(content) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(dock)
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        })
    }

    private fun buildTaskControls(content: LinearLayout) {
        options = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        content.addView(button(R.string.ai_task_options) { options.isGone = !options.isGone })
        content.addView(options)
        screenshots = MaterialSwitch(this).apply {
            setText(R.string.ai_device_agent_activity_screenshot_confirm)
            minHeight = dp(56)
            isChecked = false
        }
        options.addView(screenshots)
        if (!deviceScreenshotsSupported()) {
            options.addView(TextView(this).apply { setText(R.string.ai_device_screenshots_unsupported) })
        }
        attachmentButton = button(R.string.ai_device_agent_activity_add_file) { chooseAttachment() }
        options.addView(attachmentButton)
        removeAttachmentButton = button(R.string.ai_device_agent_activity_file_removed) {
            clearSelectedAttachment()
            renderReadyState()
        }
        removeAttachmentButton.visibility = View.GONE
        options.addView(removeAttachmentButton)
        attachmentStatus = TextView(this).apply { textSize = 13f; isSaveEnabled = false }
        options.addView(attachmentStatus)
        status = TextView(this).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            textSize = 14f
            setPadding(0, dp(8), 0, dp(8))
            isSaveEnabled = false
            isGone = true
            doAfterTextChanged { isGone = it.isNullOrBlank() }
        }
        readiness = TextView(this).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            textSize = 14f
            isSaveEnabled = false
        }
        content.addView(readiness)
        content.addView(status)
        start = button(R.string.ai_device_agent_activity_start) { startTask() }.apply { id = R.id.ai_device_start }
        stop = button(R.string.ai_device_agent_activity_stop) {
            if (readSignal != null) {
                rejectAttachment(R.string.ai_device_agent_attachment_interrupted)
                return@button
            }
            cancelPending(R.string.ai_device_stop_pending)
            graph.deviceAgentCoordinator.stop()
            taskHandle = null
            renderReadyState()
        }.apply { id = R.id.ai_device_stop }
        dock.addView(start, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        dock.addView(stop, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(button(R.string.ai_capabilities) {
            capabilityDialog?.dismiss()
            capabilityDialog = DeviceCapabilityOverview.show(this, graph.deviceAgentPolicySnapshot(), graph.deviceAgentBroker.connected, modelMedia)
        })
        content.addView(button(R.string.ai_readiness_fix) {
            val config = graph.aiConfigurationSnapshot()
            if (config == null || !config.enabled || !config.networkAllowed || !config.hasActiveKey()) {
                startActivity(Intent(this, dev.zeroinput.ime.settings.MainActivity::class.java)
                    .putExtra(dev.zeroinput.ime.settings.MainActivity.EXTRA_AI_SETTINGS, true))
            } else startActivity(Intent(this, DeviceAgentSettingsActivity::class.java))
        })
        content.addView(button(R.string.ai_device_agent_activity_open_settings) {
            startActivity(Intent(this, DeviceAgentSettingsActivity::class.java))
        })
        content.addView(button(R.string.ai_assistant_open) {
            startActivity(Intent(this, dev.zeroinput.ime.ai.AiAssistantActivity::class.java))
        })
        content.addView(TextView(this).apply {
            setText(R.string.ai_device_agent_activity_timeline)
            textSize = 16f
            setPadding(0, dp(18), 0, dp(8))
        })
        timeline = DeviceTaskTimelineView(this)
        content.addView(timeline)
    }

    private fun startTask() {
        if (!hasWindowFocus() || pendingStart != null || graph.deviceAgentCoordinator.hasActiveTask) return
        val config = graph.aiConfigurationSnapshot()
        val basePolicy = graph.deviceAgentPolicySnapshot()
        if (config == null || readinessMessage(config, basePolicy) != R.string.ai_device_agent_activity_ready) {
            renderReadyState()
            return
        }
        val packageName = targetPackage.text.toString().trim()
        val taskText = task.text.toString().trim()
        if (!packageName.matches(PACKAGE_PATTERN)) {
            targetPackage.isGone = false
            targetPackage.requestFocus()
            targetPackage.error = getString(R.string.ai_device_agent_activity_target_invalid)
            return
        }
        if (taskText.isBlank()) {
            task.error = getString(R.string.ai_device_agent_activity_task_required)
            return
        }
        if (attachmentRejected || readSignal != null) return
        if (selectedDocument != null && selectedAttachmentCapability(basePolicy) == null)
            return rejectAttachment(deniedMessage(selectedDocument?.mimeType, modelMedia))
        if (screenshots.isChecked && !canSendScreenshots(basePolicy, DeviceModelMedia.from(config.activeProvider()))) {
            renderReadyState()
            return
        }
        if (!targetPermitted(basePolicy, packageName)) return
        if (!graph.deviceAgentBroker.canStart(basePolicy, packageName)) {
            status.setText(R.string.ai_device_launch_expired)
            renderReadyState()
            return
        }
        timeline.clear()
        val request = PendingStart(packageName, taskText, basePolicy.allowScreenshots && screenshots.isChecked,
            DeviceAgentLaunchGuard(SystemClock.elapsedRealtime(), graph.aiDataGeneration.current(), config, basePolicy))
        screenshots.isChecked = false
        if (graph.deviceAgentBroker.currentWindow()?.packageName != packageName) {
            openTargetAndWait(request)
            return
        }
        launchTask(request)
    }

    private fun targetPermitted(policy: DeviceAgentPolicy, target: String): Boolean {
        val decision = DeviceAgentPolicyEvaluator(packageName).checkTarget(policy, target)
        if (decision.allowed) return true
        status.setText(when (decision.reason) {
            DevicePolicyReason.PACKAGE_NOT_ALLOWED -> R.string.ai_device_target_not_allowed
            DevicePolicyReason.TARGET_MISMATCH -> R.string.ai_device_agent_activity_target_invalid
            DevicePolicyReason.CATEGORY_NOT_ALLOWED -> R.string.ai_device_observation_required
            else -> R.string.ai_device_agent_activity_disclosure_required
        })
        return false
    }

    private fun reviewListWorkflow() {
        if (!hasWindowFocus() || !listWorkflow.isEnabled) return
        val target = targetPackage.text.toString().trim()
        if (!listTargetChosen || !target.matches(PACKAGE_PATTERN)) {
            chooseTargetApp()
            return
        }
        val config = graph.aiConfigurationSnapshot() ?: return
        val policy = graph.deviceAgentPolicySnapshot()
        if (!targetPermitted(policy, target)) return
        val generation = graph.aiDataGeneration.current()
        val marker = LocalWorkbenchField(this).apply {
            id = R.id.ai_device_list_marker
            setSingleLine(true)
            hint = getString(R.string.ai_device_list_marker_hint)
            limitTo(DeviceListWorkflow.MAX_MARKER_CHARS)
            onLimit = { error = getString(R.string.ai_device_list_marker_invalid) }
        }
        listDialog?.dismiss()
        val dialog = MaterialAlertDialogBuilder(this).setTitle(R.string.ai_device_list_workflow)
            .setMessage(getString(R.string.ai_device_list_review, target))
            .setView(LinearLayout(this).apply {
                setPadding(dp(24), 0, dp(24), 0)
                addView(marker)
            })
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ai_device_list_open, null)
            .create()
        listDialog = dialog
        dialog.setOnDismissListener {
            marker.text?.clear()
            if (listDialog === dialog) listDialog = null
        }
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (listDialog !== dialog || dialog.window?.decorView?.hasWindowFocus() != true) return@setOnClickListener
            val plan = DeviceListWorkflow.create(marker.text.toString())
            if (plan == null) {
                marker.error = getString(R.string.ai_device_list_marker_invalid)
                return@setOnClickListener
            }
            dialog.dismiss()
            if (!graph.aiDataGeneration.isCurrent(generation) || graph.aiConfigurationSnapshot() != config ||
                !policy.sameLaunchPolicy(graph.deviceAgentPolicySnapshot()) || isFinishing || isDestroyed ||
                targetPackage.text.toString().trim() != target || pendingStart != null ||
                graph.deviceAgentCoordinator.hasActiveTask || !graph.deviceAgentBroker.canStart(policy, target)) {
                status.setText(R.string.ai_device_launch_expired)
                return@setOnClickListener
            }
            timeline.clear()
            clearSelectedAttachment()
            val guard = DeviceAgentLaunchGuard(SystemClock.elapsedRealtime(), generation, config, policy)
            val request = PendingStart(target, "", false, guard, plan)
            openTargetAndWait(request)
        }
    }

    private fun launchTask(start: PendingStart) {
        val policy = graph.deviceAgentPolicySnapshot()
        if (!start.guard.consume(SystemClock.elapsedRealtime(), graph.aiDataGeneration.current(), graph.aiConfigurationSnapshot(), policy)) {
            status.setText(R.string.ai_device_launch_expired)
            renderReadyState()
            return
        }
        val plan = start.listWorkflow
        if (plan != null) {
            taskHandle = graph.deviceAgentCoordinator.startListWorkflow(start.packageName, policy, plan) {}
            renderReadyState()
            return
        }
        if (attachmentRejected || readSignal != null) return
        val attachmentCapability = selectedAttachmentCapability(policy)
        if (selectedDocument != null && attachmentCapability == null)
            return rejectAttachment(deniedMessage(selectedDocument?.mimeType, modelMedia))
        val attachmentUri = selectedDocument?.uri
        val attachmentLabel = selectedDocument?.displayName
        val attachmentTarget = attachmentCapability?.let { capability -> attachmentUri?.let { capability to it } }
        taskHandle = graph.deviceAgentCoordinator.start(
            task = start.task,
            targetPackage = start.packageName,
            policy = policy.copy(
                allowScreenshots = policy.allowScreenshots && start.allowScreenshots,
            ),
            // The selected URI is read only if the model requests its fixed Stage 6 tool;
            // this avoids sending the same document once as an attachment and again as a tool result.
            attachments = emptyList(),
            selectedMime = selectedDocument?.mimeType,
            stage6Targets = attachmentTarget?.let { mapOf(it.first to it.second) }.orEmpty(),
            stage6TargetLabels = if (attachmentCapability != null && attachmentLabel != null) {
                mapOf(attachmentCapability to attachmentLabel)
            } else emptyMap(),
            listener = {},
        )
        clearSelectedAttachment()
        renderReadyState()
    }

    private fun openTargetAndWait(start: PendingStart) {
        val launchIntent = packageManager.getLaunchIntentForPackage(start.packageName)
        if (launchIntent == null) {
            status.setText(R.string.ai_device_agent_activity_target_unavailable)
            return
        }
        pendingStart = start
        launchingTarget = true
        leftForTarget = false
        status.setText(R.string.ai_device_agent_activity_opening_target)
        runCatching { startActivity(launchIntent) }.onFailure {
            cancelPending(R.string.ai_device_agent_activity_target_unavailable)
        }
        renderReadyState()
        schedulePendingStart()
    }

    private fun schedulePendingStart() {
        mainHandler.removeCallbacks(pendingStarter)
        if (pendingStart != null) mainHandler.postDelayed(pendingStarter, 250L)
    }

    private fun tryStartPending() {
        val start = pendingStart ?: return
        val now = SystemClock.elapsedRealtime()
        if (isFinishing || isDestroyed || !start.guard.current(now,
                graph.aiDataGeneration.current(), graph.aiConfigurationSnapshot(), graph.deviceAgentPolicySnapshot())) {
            cancelPending(if (start.guard.timedOut(now)) R.string.ai_device_agent_activity_target_not_ready
                else R.string.ai_device_launch_expired)
            renderReadyState()
            return
        }
        val window = graph.deviceAgentBroker.currentWindow()
        if (start.listWorkflow != null && start.firstTargetWindow != null && window != start.firstTargetWindow) {
            cancelPending(R.string.ai_device_launch_expired)
            renderReadyState()
            return
        }
        if (window?.packageName == start.packageName) {
            if (start.listWorkflow != null && start.firstTargetWindow == null) {
                // Do not bind the lease while the newly opened app is publishing its initial view tree.
                start.firstTargetWindow = window
                schedulePendingStart()
                return
            }
            pendingStart = null
            launchingTarget = false
            leftForTarget = false
            launchTask(start)
        } else {
            schedulePendingStart()
        }
    }

    private fun renderEvent(event: DeviceAgentEvent, newTask: Boolean) {
        // A task started by another surface now owns the timeline and status.
        if (newTask) cancelPending()
        timeline.append(event, newTask)
        when (event) {
            is DeviceAgentEvent.State -> status.text = DeviceAgentDescriptions(this).status(event.state)
            is DeviceAgentEvent.ApprovalRequired, is DeviceAgentEvent.TaskApprovalRequired -> status.setText(R.string.ai_task_approval_hint)
            is DeviceAgentEvent.ActionFinished -> status.setText(DeviceTaskTimelineView.resultLabel(event.result.status))
            is DeviceAgentEvent.Completed -> status.setText(R.string.ai_device_agent_activity_complete)
            is DeviceAgentEvent.Failed -> status.text = event.message
        }
        if (!graph.deviceAgentCoordinator.hasActiveTask) {
            taskHandle = null
            start.setText(R.string.ai_task_start_new)
        }
        renderReadyState()
    }

    private fun showExamples() {
        val values = resources.getStringArray(R.array.ai_task_examples)
        appDialog?.dismiss()
        appDialog = MaterialAlertDialogBuilder(this).setTitle(R.string.ai_task_examples)
            .setItems(values) { _, index ->
                if (graph.deviceAgentCoordinator.hasActiveTask || pendingStart != null) return@setItems
                if (task.text.isNotBlank()) task.error = getString(R.string.ai_task_clear_draft)
                else { task.setText(values[index]); task.requestFocus() }
            }.setNegativeButton(R.string.cancel, null).create().also {
                it.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE); it.show()
            }
    }

    private fun readinessMessage(config: AiConfiguration?, policy: DeviceAgentPolicy): Int =
        when {
            !graph.settings.learningEnabled || graph.settings.incognitoMode -> R.string.ai_assistant_privacy_blocked
            config == null -> R.string.ai_assistant_configuration_loading
            !config.enabled || !config.networkAllowed -> R.string.ai_assistant_network_disabled
            !config.hasActiveKey() -> R.string.ai_assistant_configuration_required
            !policy.enabled || !policy.disclosureAccepted -> R.string.ai_device_agent_activity_disclosure_required
            DeviceActionCategory.OBSERVE !in policy.allowedCategories -> R.string.ai_device_observation_required
            !graph.deviceAgentBroker.connected -> R.string.ai_device_agent_not_authorized
            !graph.deviceAgentBroker.unlocked() -> R.string.ai_assistant_privacy_blocked
            else -> R.string.ai_device_agent_activity_ready
        }

    private fun canSendScreenshots(policy: DeviceAgentPolicy, media: DeviceModelMedia): Boolean =
        deviceScreenshotsSupported() && policy.allowScreenshots && media.images

    private fun renderReadyState() {
        if (!::start.isInitialized) return
        val busy = graph.deviceAgentCoordinator.hasActiveTask || pendingStart != null
        val config = graph.aiConfigurationSnapshot()
        val policy = graph.deviceAgentPolicySnapshot()
        val readyMessage = readinessMessage(config, policy)
        val media = DeviceModelMedia.from(config?.activeProvider())
        val ready = readyMessage == R.string.ai_device_agent_activity_ready
        start.isEnabled = !busy && !attachmentRejected && readSignal == null && ready
        readiness.isGone = pendingStart == null && ready && !start.isEnabled
        readiness.text = buildList {
            add(getString(if (pendingStart != null) R.string.ai_device_task_waiting else readyMessage))
            if (ready) {
                if (!media.images && ((deviceScreenshotsSupported() && policy.allowScreenshots) ||
                        policy.permitsStage6(DeviceStage6Capability.CAMERA)))
                    add(getString(R.string.ai_device_no_images))
                if (!media.audio && policy.permitsStage6(DeviceStage6Capability.MICROPHONE))
                    add(getString(R.string.ai_device_no_audio))
            }
        }.joinToString("\n")
        listWorkflow.isEnabled = start.isEnabled && DeviceActionCategory.POINTER in policy.allowedCategories
        stop.isEnabled = busy || readSignal != null
        stop.setText(if (readSignal != null) R.string.ai_device_agent_attachment_cancel else R.string.ai_device_agent_activity_stop)
        examples.isEnabled = !busy
        targetPackage.isEnabled = !busy
        task.isEnabled = !busy
        chooseApp.isEnabled = !busy && readSignal == null
        val canCapture = canSendScreenshots(policy, media)
        if (!canCapture) screenshots.isChecked = false
        screenshots.isEnabled = !busy && canCapture
        attachmentButton.isEnabled = !busy && readSignal == null
        removeAttachmentButton.isEnabled = !busy && (selectedDocument != null || attachmentRejected)
    }

    override fun onStart() {
        super.onStart()
        connectionObserver = graph.deviceAgentBroker.observeConnection {
            if (!isFinishing && !isDestroyed) renderReadyState()
        }
    }

    override fun onStop() {
        connectionObserver?.close()
        connectionObserver = null
        super.onStop()
        appDialog?.dismiss()
        listDialog?.dismiss()
        capabilityDialog?.dismiss()
        if (readSignal != null) rejectAttachment(R.string.ai_device_agent_attachment_interrupted)
        else cancelSelectionRead()
        if (launchingTarget && pendingStart != null) leftForTarget = true
        else cancelPending(R.string.ai_device_stop_pending)
    }

    override fun onRetainCustomNonConfigurationInstance(): Any? = taskHandle

    override fun onDestroy() {
        clearSelectedAttachment()
        cancelPending()
        observer?.close()
        settingsObserver?.close()
        configurationObserver?.close()
        availabilityObserver?.close()
        configurationObserver = null
        availabilityObserver = null
        observer = null
        settingsObserver = null
        if (isFinishing && !isChangingConfigurations) taskHandle?.cancel()
        if (!isChangingConfigurations) taskHandle = null
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (!::status.isInitialized) return
        if (leftForTarget) cancelPending(R.string.ai_device_stop_pending)
        renderReadyState()
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.clear() }

    private fun cancelPending(message: Int? = null) {
        val request = pendingStart ?: return
        request.guard.cancel()
        pendingStart = null
        launchingTarget = false
        leftForTarget = false
        mainHandler.removeCallbacks(pendingStarter)
        if (message != null) status.setText(message)
    }

    private fun chooseTargetApp() {
        val generation = ++dataGeneration
        val policy = graph.deviceAgentPolicySnapshot()
        val manager = applicationContext.packageManager
        val ownPackage = applicationContext.packageName
        val owner = WeakReference(this)
        val dispatcher = mainHandler
        chooseApp.isEnabled = false
        try {
            graph.aiDocumentExecutor.execute {
                val choices = runCatching { DeviceAgentAppChoices.load(manager, policy, ownPackage) }
                dispatcher.post {
                    val activity = owner.get() ?: return@post
                    if (activity.isFinishing || activity.isDestroyed || activity.dataGeneration != generation) return@post
                    activity.chooseApp.isEnabled = true
                    choices.fold(activity::showAppChoices) { activity.status.setText(R.string.ai_device_choose_app_failed) }
                }
            }
        } catch (_: RejectedExecutionException) {
            chooseApp.isEnabled = true
            status.setText(R.string.ai_device_choose_app_failed)
        }
    }

    private fun showAppChoices(discovery: DeviceAgentAppChoices.Discovery) {
        if (discovery.apps.isEmpty()) {
            status.setText(if (discovery.truncated) R.string.ai_device_search_limited else R.string.ai_device_choose_app_empty)
            return
        }
        appDialog?.dismiss()
        appDialog = DeviceAppChoiceDialog.show(this, discovery.apps, discovery.truncated) { choice ->
            if (!graph.deviceAgentCoordinator.hasActiveTask && pendingStart == null) {
                targetPackage.setText(choice.packageName)
                chooseApp.text = choice.label.ifBlank { choice.packageName }
            }
        }
    }

    private fun button(label: Int, action: () -> Unit) = MaterialButton(this).apply {
        setText(label)
        isAllCaps = false
        minHeight = dp(48)
        setOnClickListener { action() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun chooseAttachment() {
        val policy = graph.deviceAgentPolicySnapshot()
        val types = DeviceAttachmentTypes.allowed(policy, modelMedia)
        if (types.isEmpty()) {
            attachmentStatus.setText(if (policy.permitsStage6(DeviceStage6Capability.MEDIA)) R.string.ai_device_media_unavailable
                else R.string.ai_device_agent_attachment_disabled)
            return
        }
        launchSystemPage { attachmentPicker.launch(types) }
    }

    private fun acceptAttachment(result: Result<SelectedDocument>) {
        mainHandler.removeCallbacks(attachmentDeadline)
        attachmentRead = null
        readSignal = null
        val value = result.getOrElse {
            return rejectAttachment(if (it is AttachmentDenied) it.reason else R.string.ai_attachment_failed)
        }
        if (DeviceAttachmentTypes.permitted(graph.deviceAgentPolicySnapshot(), value.mimeType, modelMedia) == null)
            return rejectAttachment(deniedMessage(value.mimeType, modelMedia))
        selectedDocument = value
        attachmentRejected = false
        removeAttachmentButton.setText(R.string.ai_device_agent_activity_file_removed)
        removeAttachmentButton.visibility = View.VISIBLE
        attachmentStatus.setText(R.string.ai_device_agent_activity_file_selected)
        renderReadyState()
    }

    private fun rejectAttachment(message: Int = R.string.ai_device_agent_attachment_disabled) {
        clearSelectedAttachment()
        attachmentRejected = true
        options.isGone = false
        removeAttachmentButton.setText(R.string.ai_device_agent_attachment_skip)
        removeAttachmentButton.visibility = View.VISIBLE
        attachmentStatus.setText(message)
        renderReadyState()
    }

    private fun clearSelectedAttachment() {
        cancelSelectionRead()
        selectedDocument = null
        attachmentRejected = false
        if (::attachmentStatus.isInitialized) attachmentStatus.text = ""
        if (::removeAttachmentButton.isInitialized) removeAttachmentButton.visibility = View.GONE
    }

    private fun cancelSelectionRead() {
        dataGeneration++
        val signal = readSignal ?: return
        readSignal = null
        mainHandler.removeCallbacks(attachmentDeadline)
        signal.cancel()
        attachmentRead?.cancel(false)
        attachmentRead = null
        BoundedExecutors.purge(graph.deviceAttachmentExecutor)
    }

    private fun selectedAttachmentCapability(policy: DeviceAgentPolicy): DeviceStage6Capability? =
        selectedDocument?.let { DeviceAttachmentTypes.permitted(policy, it.mimeType, modelMedia) }

    private class AttachmentDenied(val reason: Int) : IllegalArgumentException()

    companion object {
        private fun deniedMessage(mime: String?, media: DeviceModelMedia) = when (DeviceAttachmentTypes.category(mime)) {
            DeviceStage6Capability.FILES -> R.string.ai_device_agent_activity_file_disabled
            DeviceStage6Capability.MEDIA -> if (mime != null && !media.supports(mime)) R.string.ai_device_media_unavailable
                else R.string.ai_device_agent_media_disabled
            else -> R.string.ai_attachment_failed
        }

        private fun inspectSelectedDocument(resolver: android.content.ContentResolver, uri: Uri,
            cancellation: DeviceStage6Cancellation, policy: DeviceAgentPolicy, media: DeviceModelMedia): SelectedDocument {
            require(uri.scheme == android.content.ContentResolver.SCHEME_CONTENT)
            check(!cancellation.isCancelled)
            val mimeType = requireNotNull(resolver.getType(uri))
                .lowercase().substringBefore(';')
            check(!cancellation.isCancelled)
            if (DeviceAttachmentTypes.permitted(policy, mimeType, media) == null) throw AttachmentDenied(deniedMessage(mimeType, media))
            val displayName = DeviceStage6Queries(resolver, cancellation) { !cancellation.isCancelled }.use { queries ->
                queries.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            }.orEmpty().takeWholeCodePoints(128).filterNot(Char::isISOControl).ifBlank { "selected item" }
            check(!cancellation.isCancelled)
            return SelectedDocument(uri.toString(), mimeType, displayName)
        }

        const val EXTRA_TARGET_PACKAGE = "dev.zeroinput.ime.ai.device.TARGET_PACKAGE"
        private const val ATTACHMENT_CHECK_TIMEOUT_MS = 15_000L
        private val PACKAGE_PATTERN = Regex("[A-Za-z0-9_][A-Za-z0-9_.]{0,254}")
    }

    private data class SelectedDocument(val uri: String, val mimeType: String, val displayName: String)

    private class PendingStart(
        val packageName: String,
        val task: String,
        val allowScreenshots: Boolean,
        val guard: DeviceAgentLaunchGuard,
        val listWorkflow: DeviceListWorkflow? = null,
    ) {
        var firstTargetWindow: DeviceWindowIdentity? = null
    }
}
