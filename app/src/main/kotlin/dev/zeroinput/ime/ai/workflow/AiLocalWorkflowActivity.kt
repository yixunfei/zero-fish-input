package dev.zeroinput.ime.ai.workflow

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.OperationCanceledException
import android.os.SystemClock
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ai.AiDocumentTextReader
import dev.zeroinput.ime.ai.AiNewDocumentWriter
import dev.zeroinput.ime.ai.AiStandalonePolicy
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.ime.input.isPrivateDraftDeviceAvailable
import dev.zeroinput.program.LocalWorkflow
import java.lang.ref.WeakReference
import java.util.concurrent.CancellationException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

class AiLocalWorkflowActivity : AppCompatActivity() {
    private val graph get() = (application as ZeroInputApplication).graph
    private lateinit var panel: AiLocalWorkflowView
    private val foreground = AtomicBoolean()
    private var resumed = false
    private var deviceAvailable = false
    private var lease: WorkflowLease? = null
    private var plan: Plan? = null
    private var input: WorkflowDocument? = null
    private var destination: WorkflowDocument? = null
    private var preview: Preview? = null
    private var approval: WorkflowApproval? = null
    private var operation: WorkflowOperation? = null
    private var queuedTask: Runnable? = null
    private var phase = Phase.EDIT
    private var settings: AutoCloseable? = null
    private var configuration: AutoCloseable? = null
    private var availability: AutoCloseable? = null
    private var uncertainWrite = false
    private var handoff: Handoff? = null
    private var lastPickerCode = 0
    private val expiry = Runnable { reset(R.string.ai_workflow_expired, erase = true) }
    private val operationExpiry = Runnable { reset(R.string.ai_workflow_expired, erase = false) }
    private val pickerExpiry = Runnable { reset(R.string.ai_workflow_expired, erase = true) }

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                foreground.set(false)
                deviceAvailable = false
                reset(erase = true)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent = Intent()
        uncertainWrite = savedInstanceState?.getBoolean(WRITE_UNCERTAIN) == true
        lastPickerCode = savedInstanceState?.getInt(LAST_PICKER_CODE) ?: 0
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        panel = AiLocalWorkflowView(this)
        setContentView(panel)
        ViewCompat.setOnApplyWindowInsetsListener(panel) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        panel.bind(
            onBack = ::finish,
            onTemplate = { if (allowed()) panel.loadExample() },
            onReview = ::reviewTemplate,
            onReadPicker = { launchPicker(WorkflowEffect.READ) },
            onRead = ::approveRead,
            onWritePicker = { launchPicker(WorkflowEffect.WRITE) },
            onWrite = ::approveWrite,
            onStop = { reset(R.string.ai_workflow_ended, erase = true) },
            onEdit = { if (lease != null) reset(erase = false) },
            onLimit = { reset(R.string.ai_workflow_invalid_template, erase = false) },
        )
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        settings = graph.settings.addChangeListener(::policyChanged)
        configuration = graph.observeAiConfiguration(::policyChanged)
        val owner = WeakReference(this)
        availability = graph.observeAiAvailability {
            main.post { owner.get()?.availabilityChanged() }
        }
        if (uncertainWrite) panel.notice(R.string.ai_workflow_uncertain)
        update()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        deviceAvailable = checkDevice()
        syncForeground()
    }

    override fun onPause() {
        resumed = false
        foreground.set(false)
        if (handoff == null) reset(erase = true) else update()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!::panel.isInitialized) return
        if (hasFocus) deviceAvailable = checkDevice()
        syncForeground()
        if (!hasFocus && handoff == null && lease != null) reset(erase = true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(Intent())
        reset(erase = true)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.clear()
        if (lastPickerCode != 0) outState.putInt(LAST_PICKER_CODE, lastPickerCode)
        if (uncertainWrite || operation?.dispatched == true) outState.putBoolean(WRITE_UNCERTAIN, true)
    }

    override fun onDestroy() {
        foreground.set(false)
        reset(erase = true)
        settings?.close()
        configuration?.close()
        availability?.close()
        unregisterReceiver(screenOff)
        super.onDestroy()
    }

    private fun policyChanged() {
        foreground.set(false)
        val owner = WeakReference(this)
        main.post { owner.get()?.takeUnless { it.isDestroyed }?.let { page ->
            page.reset(erase = true)
            page.syncForeground()
        } }
    }

    private fun syncForeground() {
        foreground.set(resumed && hasWindowFocus() && !isFinishing && baseAllowed())
        if (foreground.get()) consumePickerResult()
        update()
    }

    private fun availabilityChanged() {
        if (!resumed || isFinishing || isDestroyed || !hasWindowFocus()) return
        deviceAvailable = deviceAvailable && checkDevice()
        if (!baseAllowed() || lease?.current() == false) {
            foreground.set(false)
            reset(erase = true)
        } else if (lease == null && handoff == null) {
            // A configuration publication can enable editing, never resume an old picker or approval.
            foreground.set(true)
            update()
        }
    }

    private fun baseAllowed() = graph.aiConfigurationSnapshot()?.enabled == true &&
        AiStandalonePolicy.allows(graph.settings.learningEnabled, graph.settings.incognitoMode, deviceAvailable)

    private fun checkDevice() = isPrivateDraftDeviceAvailable(this) &&
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    private fun allowed() = foreground.get() && baseAllowed() && checkDevice()

    private fun reviewTemplate() {
        if (!allowed() || phase != Phase.EDIT || handoff != null) return
        uncertainWrite = false
        val (columns, steps) = panel.draft()
        lease = WorkflowLease(graph.aiDataGeneration, foreground)
        main.postDelayed(expiry, 300_000)
        phase = Phase.CHECKING
        execute { op ->
            val template = LocalWorkflow.compile(columns, steps) { !op.current() }
                ?: return@execute Outcome.Failed(R.string.ai_workflow_invalid_template)
            Outcome.Checked(Plan(template, WorkflowDocuments.digest(columns + "\u0000" + steps)))
        }
    }

    @Suppress("DEPRECATION")
    private fun launchPicker(effect: WorkflowEffect) {
        val current = lease ?: return
        if (!allowed() || !current.active() || handoff != null) return
        val intent = when (effect) {
            WorkflowEffect.READ -> {
                if (phase !in setOf(Phase.READY, Phase.APPROVE_READ)) return
                input = null
                Intent(Intent.ACTION_OPEN_DOCUMENT).setType("text/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, AiDocumentTextReader.csvTypes.toTypedArray())
            }
            WorkflowEffect.WRITE -> {
                if (phase !in setOf(Phase.PREVIEW, Phase.APPROVE_WRITE) || preview == null) return
                destination = null
                Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json")
                    .putExtra(Intent.EXTRA_TITLE, "ZeroInput-summary.json")
            }
        }
        approval = null
        // A provider may return after expiry, including after recreation. Never reuse a request code
        // or retain a callback that could buffer the old document URI for another handoff.
        if (lastPickerCode !in 0 until MAX_PICKER_CODE) {
            reset(R.string.ai_workflow_document_error, erase = true)
            finish()
            return
        }
        val code = ++lastPickerCode
        val deadline = minOf(current.deadline, SystemClock.elapsedRealtime() + 120_000)
        handoff = Handoff(current, code, effect, deadline)
        phase = Phase.PICKING
        main.postDelayed(pickerExpiry, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1))
        update()
        try {
            startActivityForResult(intent.addCategory(Intent.CATEGORY_OPENABLE), code)
        } catch (_: RuntimeException) {
            reset(R.string.ai_workflow_document_error, erase = false)
        }
    }

    @Deprecated("The request code identifies a single, expiring picker handoff")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val pick = handoff ?: return
        if (pick.code != requestCode || pick.result != null) return
        pick.result = PickResult(if (resultCode == Activity.RESULT_OK) data?.data else null)
        consumePickerResult()
    }

    private fun consumePickerResult() {
        val pick = handoff ?: return
        val result = pick.result ?: return
        if (!foreground.get()) return
        handoff = null
        main.removeCallbacks(pickerExpiry)
        if (!allowed() || lease !== pick.lease || !pick.lease.active() || SystemClock.elapsedRealtime() >= pick.deadline) {
            reset(R.string.ai_workflow_expired, erase = true)
            return
        }
        val uri = result.uri
        if (uri == null) {
            phase = if (pick.effect == WorkflowEffect.READ) Phase.READY else Phase.PREVIEW
            update()
            return
        }
        val context = applicationContext
        execute { op -> Outcome.Picked(pick.effect, WorkflowDocuments.identify(context, uri, pick.effect, op)) }
    }

    private fun approveRead() {
        val selected = input ?: return
        val template = plan ?: return
        if (phase != Phase.APPROVE_READ || !consume(WorkflowEffect.READ, selected, null)) return
        phase = Phase.RUNNING
        val resolver = applicationContext.contentResolver
        execute { op ->
            val csv = WorkflowDocuments.read(resolver, selected, op)
            val json = LocalWorkflow.run(template.template, csv) { !op.current() }
                ?: return@execute Outcome.Failed(R.string.ai_workflow_invalid_csv)
            Outcome.Calculated(Preview(json, WorkflowDocuments.digest(json)))
        }
    }

    private fun approveWrite() {
        val selected = destination ?: return
        val output = preview ?: return
        if (phase != Phase.APPROVE_WRITE || !consume(WorkflowEffect.WRITE, selected, output.digest)) return
        phase = Phase.WRITING
        val resolver = applicationContext.contentResolver
        execute { op -> Outcome.Written(WorkflowDocuments.write(resolver, selected, output.json, output.digest, op)) }
    }

    private fun consume(effect: WorkflowEffect, selected: WorkflowDocument, digest: String?): Boolean {
        if (!allowed()) return false
        val expected = effectKey(effect, selected, digest) ?: return false
        val accepted = approval?.consume(expected) == true
        approval = null
        return accepted
    }

    private fun effectKey(effect: WorkflowEffect, selected: WorkflowDocument, digest: String?): WorkflowEffectKey? {
        val current = lease ?: return null
        val template = plan ?: return null
        return WorkflowEffectKey(current, effect, template.version, selected.key, digest)
    }

    private fun execute(work: (WorkflowOperation) -> Outcome) {
        val current = lease ?: return
        if (!current.active() || operation != null) return
        val pending = WorkflowOperation(current)
        operation = pending
        val owner = WeakReference(this)
        main.postDelayed(operationExpiry, 30_000L)
        update()
        val task = Runnable {
            val outcome = try {
                check(pending.current())
                work(pending)
            } catch (failure: AiDocumentTextReader.InvalidText) {
                Outcome.Failed(when (failure.problem) {
                    AiDocumentTextReader.Problem.EMPTY -> R.string.ai_workflow_empty_csv
                    AiDocumentTextReader.Problem.TOO_LARGE -> R.string.ai_workflow_large_csv
                    AiDocumentTextReader.Problem.ENCODING -> R.string.ai_workflow_csv_encoding
                })
            } catch (_: OperationCanceledException) {
                Outcome.Failed(R.string.ai_workflow_ended)
            } catch (_: CancellationException) {
                Outcome.Failed(R.string.ai_workflow_ended)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                Outcome.Failed(R.string.ai_workflow_ended)
            } catch (_: Exception) {
                Outcome.Failed(R.string.ai_workflow_document_error)
            }
            main.post { owner.get()?.publish(pending, outcome) }
        }
        queuedTask = task
        try {
            graph.aiDocumentExecutor.execute(task)
        } catch (_: RejectedExecutionException) {
            reset(R.string.ai_workflow_busy, erase = false)
        }
    }

    private fun publish(pending: WorkflowOperation, outcome: Outcome) {
        if (operation !== pending) return
        if (!allowed() || !pending.current()) {
            reset(R.string.ai_workflow_expired, erase = true)
            return
        }
        operation = null
        queuedTask = null
        main.removeCallbacks(operationExpiry)
        when (outcome) {
            is Outcome.Checked -> { plan = outcome.plan; phase = Phase.READY }
            is Outcome.Picked -> reviewDocument(outcome.effect, outcome.document)
            is Outcome.Calculated -> { preview = outcome.preview; phase = Phase.PREVIEW }
            is Outcome.Written -> reset(
                when (outcome.result) {
                    AiNewDocumentWriter.Result.SAVED -> R.string.ai_workflow_saved
                    AiNewDocumentWriter.Result.FAILED -> R.string.ai_workflow_write_failed
                    AiNewDocumentWriter.Result.UNCERTAIN -> R.string.ai_workflow_uncertain
                },
                erase = true,
            )
            is Outcome.Failed -> reset(outcome.status, erase = false)
        }
        update()
    }

    private fun reviewDocument(effect: WorkflowEffect, document: WorkflowDocument) {
        if (effect == WorkflowEffect.WRITE && input?.key == document.key) {
            reset(R.string.ai_workflow_write_failed, erase = false)
            return
        }
        val key = effectKey(effect, document, if (effect == WorkflowEffect.WRITE) preview?.digest else null) ?: return
        approval = WorkflowApproval(key)
        if (effect == WorkflowEffect.READ) {
            input = document
            phase = Phase.APPROVE_READ
        } else {
            destination = document
            phase = Phase.APPROVE_WRITE
        }
    }

    private fun reset(status: Int? = null, erase: Boolean) {
        lease?.revoke()
        val running = operation
        val uncertain = running?.revokeBeforeWrite() == true
        if (uncertain || status == R.string.ai_workflow_uncertain) uncertainWrite = true
        queuedTask?.let { task -> BoundedExecutors.cancelQueued(graph.aiDocumentExecutor) { it === task } }
        queuedTask = null
        operation = null
        lease = null
        plan = null
        input = null
        destination = null
        preview = null
        approval = null
        handoff = null
        phase = Phase.EDIT
        main.removeCallbacks(expiry)
        main.removeCallbacks(operationExpiry)
        main.removeCallbacks(pickerExpiry)
        if (running != null) {
            val signal = running.signal
            try { graph.aiCancellationExecutor.execute { signal.cancel() } } catch (_: RejectedExecutionException) { }
        }
        if (erase) panel.erase()
        panel.notice(if (uncertainWrite) R.string.ai_workflow_uncertain else status)
        update()
    }

    private fun update() {
        panel.present(phase, foreground.get() && baseAllowed(), input, destination, preview?.json)
    }

    internal enum class Phase { EDIT, CHECKING, READY, PICKING, APPROVE_READ, RUNNING, PREVIEW, APPROVE_WRITE, WRITING }
    private class Plan(val template: LocalWorkflow.Template, val version: String)
    private class Preview(val json: String, val digest: String)
    private class PickResult(val uri: Uri?)
    private class Handoff(val lease: WorkflowLease, val code: Int, val effect: WorkflowEffect, val deadline: Long) {
        var result: PickResult? = null
    }
    private sealed interface Outcome {
        class Checked(val plan: Plan) : Outcome
        class Picked(val effect: WorkflowEffect, val document: WorkflowDocument) : Outcome
        class Calculated(val preview: Preview) : Outcome
        class Written(val result: AiNewDocumentWriter.Result) : Outcome
        class Failed(val status: Int) : Outcome
    }
    private companion object {
        const val WRITE_UNCERTAIN = "writeUncertain"
        const val LAST_PICKER_CODE = "lastPickerCode"
        const val MAX_PICKER_CODE = 0xffff
        val main = Handler(Looper.getMainLooper())
    }
}
