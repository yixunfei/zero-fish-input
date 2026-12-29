package dev.zeroinput.ime.ai

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.InputFilter
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ai.api.AiLimits
import dev.zeroinput.ai.api.AiConversationSummary
import dev.zeroinput.ai.api.AiStreamEvent
import dev.zeroinput.ai.api.AiWorkspaceContext
import dev.zeroinput.ime.ai.device.DeviceCapabilityOverview
import dev.zeroinput.ime.ai.device.DeviceModelMedia
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ai.device.AiDeviceAgentActivity
import dev.zeroinput.ime.ai.program.AiLocalProgramActivity
import dev.zeroinput.ime.ai.workflow.AiLocalWorkflowActivity
import dev.zeroinput.ime.settings.MainActivity
import dev.zeroinput.ime.ui.AiAssistantPanelView
import dev.zeroinput.ime.ui.AiContextCommand

/** Private full-screen host; launching it never sends a request or collects a page. */
class AiAssistantActivity : AppCompatActivity() {
    private val graph get() = (application as ZeroInputApplication).graph
    private val main = Handler(Looper.getMainLooper())
    private lateinit var panel: AiAssistantPanelView
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) revoke()
        }
    }
    private var started = false
    private var revision = 0L
    private var configurationReadFailed = false
    private var settingsObserver: AutoCloseable? = null
    private var configurationObserver: AutoCloseable? = null
    private var localModelObserver: AutoCloseable? = null
    private var renameDialog: androidx.appcompat.app.AlertDialog? = null
    private var queueTurn = 0L
    private var dispatching = false
    private var queueConfiguration: dev.zeroinput.userdata.AiConfiguration? = null
    private var queueGeneration = -1L
    private var capabilityDialog: androidx.appcompat.app.AlertDialog? = null
    private var contextLibraryDialog: AiContextLibraryDialog? = null
    private var compactionDialog: AiCompactionDialog? = null
    private var skillSelectionDialog: AiSkillSelectionDialog? = null
    private var skillNavigationDialog: androidx.appcompat.app.AlertDialog? = null
    private val queue: AiChatQueue by lazy {
        AiChatQueue(
            ready = { hasWindowFocus() && allowed() && graph.aiConfigurationSnapshot() == queueConfiguration &&
                graph.aiDataGeneration.isCurrent(queueGeneration) },
            post = { main.post(it) },
            submit = { message ->
                queueTurn++
                panel.beginTurn(message.text)
                dispatching = true
                try { workbench.submit(message.action, message.text, message.target) }
                finally { dispatching = false }
            },
            cancel = { queueTurn++; workbench.stop() },
            changed = { messages, busy -> panel.renderQueue(messages.map { it.text }, busy, queue.paused) },
        )
    }
    private val workbench: AiWorkbenchController by lazy {
        AiWorkbenchController(
            graph.standaloneAiCoordinator, graph.aiConversations, graph.aiPersistenceExecutor,
            graph::aiConfigurationSnapshot, graph.aiDataGeneration,
            post = { main.post(it) }, allowed = ::allowed,
            generationPolicy = { AiStandalonePolicy.generationPolicy(it, allowed()) },
            turnSettled = { success ->
                val token = queueTurn
                main.post {
                    if (started && token == queueTurn && queue.busy) {
                        if (success) queue.completed() else queue.failed(recoverActive = false)
                    }
                }
            },
            render = ::renderStream, renderList = panel::renderConversations,
            renderConversation = panel::renderConversation, renderModels = panel::renderModels,
            renderContext = {
                panel.renderContext(it)
                panel.compactionState(workbench.canCompact, workbench.canUndoCompaction)
            }, renderHistoryStatus = panel::renderHistoryStatus,
            storageFailed = { Toast.makeText(this, dev.zeroinput.ime.ui.R.string.ai_storage_failed, Toast.LENGTH_LONG).show() },
            listConflict = { Toast.makeText(this, R.string.ai_history_changed, Toast.LENGTH_LONG).show() },
            renderSaveState = panel::renderSaveState,
            renderLoadState = panel::renderLoadState,
            conversationConflict = {
                panel.discardConversationHistory()
                Toast.makeText(this, R.string.ai_conversation_changed, Toast.LENGTH_LONG).show()
            },
            localModels = graph.localModels, localConversations = graph.localAiConversations,
            localEnabled = { graph.settings.localAiEnabled },
            preference = graph.settings.assistantModel,
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        intent = Intent()
        panel = AiAssistantPanelView(this)
        setContentView(panel)
        ViewCompat.setOnApplyWindowInsetsListener(panel) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        bindPanel()
    }

    private fun bindPanel() {
        panel.onSubmit = { action, text, target -> send(AiChatQueue.Message(action, text, target), false) }
        panel.onInterrupt = { action, text, target -> send(AiChatQueue.Message(action, text, target), true) }
        panel.onQueueRetry = { if (workbench.canSubmit && !workbench.savingAnswer) queue.retry(it) }
        panel.onQueueRemove = { queue.remove(it) }
        panel.onQueueEdit = { index ->
            if (panel.hasDraft()) panel.draftOccupied()
            else queue.remove(index)?.let { panel.editQueued(it.action, it.text, it.target) }
        }
        panel.onCancel = { queueTurn++; queue.failed(); workbench.cancelRequest() }
        panel.onNewConversation = {
            val clearDraft = workbench.canSubmit && !workbench.savingAnswer
            if (allowed()) workbench.newConversation { queue.reset(); if (clearDraft) panel.accepted() }
        }
        panel.onModelSelected = { queue.reset(); workbench.selectModel(it); refresh() }
        panel.onModelModeSelected = ::selectModelMode
        panel.onLocalModelSettings = ::openLocalModelSettings
        panel.onReasoningChanged = {
            if (!workbench.localMode) { queue.clear(); workbench.setReasoningMode(it) }
        }
        panel.onConversationsRequested = workbench::refreshConversations
        panel.onConversationSelected = { workbench.selectConversation(it, onStarted = queue::reset) }
        panel.onConversationDeleted = { workbench.deleteConversation(it, queue::reset) }
        panel.onConversationRename = ::renameConversation
        panel.onContextAction = { command ->
            val accepted = when (command) {
                is AiContextCommand.History -> workbench.includeHistory(command.revision, command.index, command.included)
                is AiContextCommand.Recent -> workbench.recentHistory(command.revision)
                is AiContextCommand.Clear -> workbench.clearContext(command.revision)
                is AiContextCommand.Remove -> workbench.removeReference(command.revision, command.index)
            }
            if (accepted) queue.clear()
            else {
                val message = if (workbench.localMode) dev.zeroinput.ime.ui.R.string.ai_local_context_rejected
                    else dev.zeroinput.ime.ui.R.string.ai_context_rejected
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
        panel.onSettings = {
            startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_AI_SETTINGS, true))
        }
        panel.onCapabilities = {
            capabilityDialog?.dismiss()
            capabilityDialog = DeviceCapabilityOverview.show(this, graph.deviceAgentPolicySnapshot(), graph.deviceAgentBroker.connected,
                DeviceModelMedia.from(graph.aiConfigurationSnapshot()?.activeProvider()))
        }
        panel.onContextLibrary = ::showContextLibrary
        panel.onCompact = ::showCompaction
        panel.onSkills = ::showSkills
        panel.onNativeAssistant = {
            if (allowed()) { skillNavigationDialog?.dismiss(); skillNavigationDialog = AiNativeAssistantSetup.show(this, ::allowed) }
        }
        panel.onLocalProgram = {
            if (allowed() && hasWindowFocus() && graph.aiConfigurationSnapshot()?.enabled == true) {
                startActivity(Intent(this, AiLocalProgramActivity::class.java))
            }
        }
        panel.onLocalWorkflow = {
            if (allowed() && hasWindowFocus() && graph.aiConfigurationSnapshot()?.enabled == true) {
                startActivity(Intent(this, AiLocalWorkflowActivity::class.java))
            }
        }
        panel.onToolTask = {
            if (allowed()) {
                val context = workbench.contextState
                if (!panel.hasDraft() && context.characterCount == 0 && context.messages.isEmpty() && !queue.busy && !queue.hasEntries)
                    startActivity(Intent(this, AiToolTaskActivity::class.java))
                else {
                    skillNavigationDialog?.dismiss()
                    skillNavigationDialog = MaterialAlertDialogBuilder(this).setTitle(R.string.ai_tool_title)
                        .setMessage(R.string.ai_chat_leave_for_tools).setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.ai_tool_open) { _, _ -> if (allowed()) startActivity(Intent(this, AiToolTaskActivity::class.java)) }
                        .create().also { it.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE); it.show() }
                }
            }
        }
        panel.onUndoCompaction = {
            queue.reset()
            if (!workbench.undoCompaction()) Toast.makeText(this, R.string.ai_compaction_unavailable, Toast.LENGTH_SHORT).show()
        }
        panel.onDeviceAgent = {
            val policy = graph.deviceAgentPolicySnapshot()
            val destination = if (policy.enabled && policy.disclosureAccepted) AiDeviceAgentActivity::class.java
                else dev.zeroinput.ime.ai.device.DeviceAgentSettingsActivity::class.java
            startActivity(Intent(this, destination))
        }
    }

    private fun selectModelMode(local: Boolean) {
        if (local && !graph.settings.localAiEnabled) { openLocalModelSettings(); return }
        queue.reset()
        if (workbench.selectMode(local)) {
            contextLibraryDialog?.close()
            compactionDialog?.close()
            skillSelectionDialog?.close()
            panel.clear()
            panel.renderLocalModelMode(local)
            refresh()
        }
    }

    private fun openLocalModelSettings() {
        if (allowed()) startActivity(Intent(this, dev.zeroinput.ime.localmodel.LocalModelSettingsActivity::class.java))
    }

    private fun send(message: AiChatQueue.Message, interrupt: Boolean) {
        if (!workbench.canSubmit || workbench.savingAnswer && (interrupt || !queue.busy)) return
        val config = graph.aiConfigurationSnapshot()
        val routeReady = if (workbench.localMode) workbench.canSubmitLocal else config?.networkAllowed == true && config.hasActiveKey()
        if (!hasWindowFocus() || !allowed() || config?.enabled != true || !routeReady ||
            (queue.busy || queue.hasEntries) && (config != queueConfiguration || !graph.aiDataGeneration.isCurrent(queueGeneration))) {
            queue.reset()
            refresh()
            return
        }
        if (!queue.busy && !queue.hasEntries) {
            queueConfiguration = graph.aiConfigurationSnapshot()
            queueGeneration = graph.aiDataGeneration.current()
        }
        if (queue.send(message, interrupt, workbench.localMode)) panel.accepted() else panel.queueFull()
    }

    private fun renderStream(event: AiStreamEvent) {
        // submit() cancels the previous workbench generation before starting its new one.
        if (dispatching && event == AiStreamEvent.Cancelled) return
        panel.render(event)
        when (event) {
            is AiStreamEvent.Completed -> queue.answered()
            is AiStreamEvent.Failed, AiStreamEvent.Cancelled -> if (queue.busy) queue.failed()
            else -> Unit
        }
    }

    private fun pauseForReview() {
        // Revoke posted continuations while this window still has focus. A pending save may finish.
        queueTurn++
        queue.pauseForReview()
        workbench.stopForEdit()
    }

    private fun selectWorkspace(contextRevision: Long, value: AiWorkspaceContext): Boolean {
        if (!workbench.selectWorkspace(contextRevision, value)) return false
        queue.clear()
        return true
    }

    private fun showContextLibrary() {
        if (!allowed() || workbench.localMode || !workbench.canSubmit) return
        pauseForReview()
        contextLibraryDialog?.close()
        var contextRevision = workbench.contextState.revision
        contextLibraryDialog = AiContextLibraryDialog(this, graph.aiContextLibrary, graph.aiPersistenceExecutor,
            graph.aiDataGeneration, { main.post(it) }, workbench.contextState, ::allowed,
            changing = {
                selectWorkspace(workbench.contextState.revision, AiWorkspaceContext())
                contextRevision = workbench.contextState.revision
            },
            apply = { value -> selectWorkspace(contextRevision, value) },
        ).also { it.show() }
    }

    private fun showCompaction() {
        if (!allowed() || !workbench.canSubmit || workbench.savingAnswer) return
        val input = workbench.compactionInput()
        if (input == null) { Toast.makeText(this, R.string.ai_compaction_unavailable, Toast.LENGTH_SHORT).show(); return }
        pauseForReview()
        compactionDialog?.close()
        val inputRevision = input.revision
        compactionDialog = AiCompactionDialog(this, input,
            start = { callback -> workbench.requestCompaction(inputRevision, callback) },
            apply = { proposal -> workbench.applyCompaction(proposal).also { if (it) queue.clear() } },
            cancel = workbench::stop,
        ).also { it.show() }
    }

    private fun showSkills() {
        if (!allowed() || workbench.localMode || !workbench.canSubmit) return
        pauseForReview()
        skillSelectionDialog?.close()
        val contextRevision = workbench.contextState.revision
        skillSelectionDialog = AiSkillSelectionDialog(this, graph.aiSkills, graph.aiPersistenceExecutor,
            graph.aiDataGeneration, { main.post(it) }, workbench.contextState, ::allowed, ::manageSkills,
            apply = { skills ->
                val value = workbench.contextState.workspace
                selectWorkspace(contextRevision, AiWorkspaceContext(value.persona, value.memories, skills))
            }).also { it.show() }
    }

    private fun manageSkills() {
        if (!allowed()) return
        if (!panel.hasDraft() && workbench.contextState.characterCount == 0) {
            startActivity(Intent(this, AiSkillsActivity::class.java)); return
        }
        skillNavigationDialog?.dismiss()
        skillNavigationDialog = MaterialAlertDialogBuilder(this).setTitle(R.string.ai_skill_leave_title)
            .setMessage(R.string.ai_skill_leave_notice).setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ai_skill_leave_confirm) { _, _ ->
                if (allowed()) startActivity(Intent(this, AiSkillsActivity::class.java))
            }.create().also { it.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE); it.show() }
    }

    override fun onStart() {
        super.onStart()
        started = true
        workbench.restoreModelMode()
        panel.renderLocalModelMode(workbench.localMode)
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        settingsObserver = graph.settings.addChangeListener { main.post { revoke() } }
        configurationObserver = graph.observeAiConfiguration { main.post { revoke() } }
        localModelObserver = graph.localModels.observe { main.post { if (started) refresh() } }
        val token = ++revision
        graph.readAiConfiguration { result -> main.post {
            if (started && token == revision) { configurationReadFailed = result.isFailure; refresh() }
        } }
        refresh()
    }

    override fun onResume() { super.onResume(); if (::panel.isInitialized) refresh() }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refresh()
    }

    private fun unlocked() = getSystemService(PowerManager::class.java)?.isInteractive == true &&
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    private fun allowed(unlocked: Boolean = unlocked()) = started && !isFinishing && !isDestroyed &&
        AiStandalonePolicy.allows(graph.settings.learningEnabled, graph.settings.incognitoMode, unlocked)

    private fun refresh() {
        if (!started) return
        val config = graph.aiConfigurationSnapshot()
        val unlocked = unlocked()
        val permitted = allowed(unlocked)
        val localAllowed = permitted && config?.enabled == true
        workbench.refreshModels()
        val ready = localAllowed && if (workbench.localMode) workbench.canSubmitLocal
            else config?.networkAllowed == true && config.hasActiveKey()
        val message = when {
            !unlocked -> R.string.ai_assistant_locked
            !permitted -> R.string.ai_assistant_restricted
            config == null && configurationReadFailed -> R.string.ai_assistant_configuration_failed
            config == null -> R.string.ai_assistant_configuration_loading
            !config.enabled -> R.string.ai_assistant_disabled
            workbench.localMode -> if (ready) R.string.local_model_route_ready else R.string.local_model_route_setup
            !config.networkAllowed -> R.string.ai_assistant_chat_offline
            !config.hasActiveKey() -> R.string.ai_assistant_chat_setup_required
            else -> R.string.ai_assistant_ready
        }
        val showSettings = permitted && !ready && (config != null || configurationReadFailed)
        panel.ready(getString(message), ready, graph.settings.aiThinkingVisible, showSettings, canChooseModel = localAllowed)
        panel.enableLocalTools(localAllowed)
    }

    private fun revoke() {
        if (!started) return
        revision++
        renameDialog?.dismiss()
        queue.reset()
        capabilityDialog?.dismiss()
        contextLibraryDialog?.close(); contextLibraryDialog = null
        compactionDialog?.close(); compactionDialog = null
        skillSelectionDialog?.close(); skillSelectionDialog = null
        skillNavigationDialog?.dismiss(); skillNavigationDialog = null
        workbench.invalidate()
        panel.clear()
        refresh()
    }

    private fun renameConversation(target: AiConversationSummary) {
        if (!allowed() || queue.busy || queue.hasEntries || !workbench.canRenameConversation) return
        renameDialog?.dismiss()
        val input = EditText(this).apply {
            setText(target.title)
            filters = arrayOf(InputFilter.LengthFilter(AiLimits.MAX_TITLE_CHARS))
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        renameDialog = MaterialAlertDialogBuilder(this)
            .setTitle(dev.zeroinput.ime.ui.R.string.ai_conversation_rename).setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(dev.zeroinput.ime.ui.R.string.ai_conversation_rename) { dialog, _ ->
                val title = input.text.toString().trim()
                if (renameDialog === dialog && allowed() && !queue.busy && !queue.hasEntries && title.isNotEmpty()) {
                    workbench.renameConversation(target, title)
                }
            }.create().also { dialog ->
                dialog.setOnDismissListener { input.text?.clear(); if (renameDialog === dialog) renameDialog = null }
                dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                dialog.show()
            }
    }

    override fun onStop() {
        started = false
        unregisterReceiver(screenOff)
        queueConfiguration = null
        queueGeneration = -1L
        revision++
        settingsObserver?.close(); settingsObserver = null
        configurationObserver?.close(); configurationObserver = null
        localModelObserver?.close(); localModelObserver = null
        renameDialog?.dismiss()
        queue.reset()
        capabilityDialog?.dismiss()
        contextLibraryDialog?.close(); contextLibraryDialog = null
        compactionDialog?.close(); compactionDialog = null
        skillSelectionDialog?.close(); skillSelectionDialog = null
        skillNavigationDialog?.dismiss(); skillNavigationDialog = null
        workbench.invalidate()
        panel.clear()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.clear() }
}
