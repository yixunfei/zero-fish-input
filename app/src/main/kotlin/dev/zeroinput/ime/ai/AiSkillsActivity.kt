package dev.zeroinput.ime.ai

import android.app.KeyguardManager
import android.content.Intent
import android.net.Uri
import android.os.*
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ai.api.*
import dev.zeroinput.ime.R
import dev.zeroinput.ime.launchSystemPage
import dev.zeroinput.ime.ZeroInputApplication
import java.lang.ref.WeakReference
import java.util.concurrent.RejectedExecutionException

/** Local declarative library. A picker result is reviewed, never activated or sent. */
class AiSkillsActivity : AppCompatActivity() {
    private val graph get() = (application as ZeroInputApplication).graph
    private val main = Handler(Looper.getMainLooper())
    private val state = AiSkillPageState()
    private var started = false
    private var library = AiSkillLibrary()
    private var session: AiLibrarySession<AiSkillLibrary>? = null
    private var editor: AlertDialog? = null
    private var pendingSave: ((AiSkillSaveResult) -> Unit)? = null
    private var observer: AutoCloseable? = null
    private var settingsObserver: AutoCloseable? = null
    private var pickerDeadline = 0L
    private var pickerData = -1L
    private var pendingUri: Uri? = null
    private var pendingDraft: AiSkillDocument.Draft? = null
    private val readTimeout = Runnable {
        state.cancelImport(timedOut = true)
        updateActions()
    }
    private lateinit var rows: LinearLayout
    private lateinit var status: TextView
    private lateinit var create: MaterialButton
    private lateinit var importButton: MaterialButton
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val valid = uri != null && pickerDeadline > 0 && SystemClock.elapsedRealtime() <= pickerDeadline &&
            graph.aiDataGeneration.isCurrent(pickerData) && !isFinishing
        pickerDeadline = 0
        pickerData = -1L
        if (valid) { pendingUri = uri; if (started && hasWindowFocus()) consumeImport() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent = Intent(); window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        status = TextView(this).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; isSaveEnabled = false }
        create = button(R.string.ai_skill_create) { showEditor() }
        importButton = button(R.string.ai_skill_import) {
            if (allowed() && state.canEdit && pickerDeadline == 0L) {
                state.clearImportError()
                updateActions()
                pickerDeadline = SystemClock.elapsedRealtime() + 120_000
                pickerData = graph.aiDataGeneration.current()
                launchSystemPage(onFailure = {
                    pickerDeadline = 0
                    pickerData = -1L
                }) { picker.launch(arrayOf("text/plain", "text/markdown", "text/x-markdown")) }
            }
        }
        body.addView(TextView(this).apply { setText(R.string.ai_skill_title); textSize = 24f })
        body.addView(TextView(this).apply { setText(R.string.ai_skill_notice) })
        body.addView(create); body.addView(importButton); body.addView(status); body.addView(rows)
        val scroll = ScrollView(this).apply { addView(body) }
        setContentView(scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            val pad = (16 * resources.displayMetrics.density).toInt()
            view.setPadding(pad + bars.left, pad + bars.top, pad + bars.right, pad + bars.bottom); insets
        }
    }

    override fun onStart() {
        super.onStart(); started = true
        if (!allowed()) { finish(); return }
        observer = graph.observeAiConfiguration { main.post { finish() } }
        settingsObserver = graph.settings.addChangeListener { main.post { finish() } }
        session = AiLibrarySession(graph.aiPersistenceExecutor, graph.aiDataGeneration, { main.post(it) }, ::loaded)
        reload()
    }

    override fun onResume() { super.onResume(); if (started) consumeImport() }
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus && started) consumeImport() }
    private fun allowed() = started && !isFinishing && !isDestroyed && graph.settings.learningEnabled && !graph.settings.incognitoMode &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun reload() {
        busy(); val repository = graph.aiSkills
        session?.run { current -> repository.read(current) }
    }
    private fun busy() {
        state.library = AiSkillPageState.Library.LOADING
        rows.removeAllViews()
        updateActions()
    }
    private fun loaded(result: Result<AiSkillLibrary>) {
        if (!allowed()) return
        val complete = pendingSave
        pendingSave = null
        result.fold({ value ->
            library = value
            state.library = AiSkillPageState.Library.READY
            render()
            updateActions()
            complete?.invoke(AiSkillSaveResult.SAVED)
            pendingDraft?.let { pendingDraft = null; showEditor(imported = it) }
        }, {
            if (complete != null && it is AiLibraryNotSaved) {
                state.library = AiSkillPageState.Library.READY
                render()
                complete(AiSkillSaveResult.NOT_SAVED)
            } else {
                state.library = AiSkillPageState.Library.FAILED
                rows.removeAllViews(); rows.addView(button(R.string.ai_library_retry) { reload() })
                complete?.invoke(AiSkillSaveResult.CONFLICT)
            }
            updateActions()
        })
    }

    private fun render() {
        rows.removeAllViews()
        if (library.skills.isEmpty()) rows.addView(TextView(this).apply { setText(R.string.ai_skill_empty) })
        library.skills.forEach { skill ->
            rows.addView(TextView(this).apply { text = skill.name; textSize = 18f })
            rows.addView(TextView(this).apply { text = skill.description })
            if (skill.requiredTools.isNotEmpty()) rows.addView(TextView(this).apply {
                text = getString(R.string.ai_skill_requirements, skill.requiredTools.joinToString(", "))
            })
            rows.addView(button(R.string.ai_library_edit) { showEditor(skill) })
            rows.addView(button(R.string.ai_library_delete) {
                if (!allowed() || !state.canEdit) return@button
                state.clearImportError()
                updateActions()
                editor?.dismiss()
                editor = MaterialAlertDialogBuilder(this).setTitle(R.string.ai_skill_delete)
                    .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ai_library_delete) { _, _ ->
                        if (allowed() && state.canEdit) save(library.skills.filterNot { it.id == skill.id })
                    }.create().also { it.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE); it.show() }
            })
        }
    }

    private fun showEditor(existing: AiSkill? = null, imported: AiSkillDocument.Draft? = null) {
        if (!allowed() || !state.canEdit) return
        state.clearImportError()
        updateActions()
        editor?.dismiss()
        editor = AiSkillEditorDialog.show(this, existing, imported, ::allowed) { value, complete ->
            save(library.skills.filterNot { it.id == value.id } + value, complete)
        }
    }

    private fun save(skills: List<AiSkill>, complete: ((AiSkillSaveResult) -> Unit)? = null) {
        val active = session
        val value = runCatching { AiSkillLibrary(skills = skills) }.getOrNull()
        if (!allowed() || !state.canEdit || active == null || value == null) {
            complete?.invoke(AiSkillSaveResult.INVALID)
            return
        }
        val repository = graph.aiSkills
        // Executor rejection can deliver failure before write returns.
        pendingSave = complete
        busy()
        active.write(library.revision, value, repository::read, repository::write, { it.revision }, ::sameSkillContent)
    }

    private fun consumeImport() {
        if (!allowed()) { pendingUri = null; return }
        val uri = pendingUri ?: return
        pendingUri = null
        val read = state.startImport(graph.aiCancellationExecutor)
        updateActions()
        val data = graph.aiDataGeneration; val dataTicket = data.current()
        val deadline = SystemClock.elapsedRealtime() + 30_000
        val current = { read.live() && data.isCurrent(dataTicket) && SystemClock.elapsedRealtime() <= deadline }
        val resolver = applicationContext.contentResolver; val owner = WeakReference(this); val handler = main
        main.removeCallbacks(readTimeout); main.postDelayed(readTimeout, 30_000)
        try {
            graph.aiDocumentExecutor.execute {
                val result = runCatching {
                    val text = AiDocumentTextReader.read(resolver, uri, read.signal, AiSkill.MAX_BYTES, current)
                    check(current())
                    AiSkillDocument.parse(text)
                }
                if (!current()) return@execute
                handler.post {
                    val activity = owner.get()
                    if (activity != null && activity.allowed() && current()) activity.imported(read, result)
                }
            }
        } catch (_: RejectedExecutionException) { imported(read, Result.failure(IllegalStateException("Import unavailable"))) }
    }

    private fun imported(read: AiDocumentToolHandle, result: Result<AiSkillDocument.Draft>) {
        if (!state.completeImport(read, result.isSuccess)) return
        main.removeCallbacks(readTimeout)
        updateActions()
        result.onSuccess { draft ->
            if (state.canEdit) showEditor(imported = draft) else pendingDraft = draft
        }
    }

    private fun button(text: Int, action: () -> Unit) = MaterialButton(this).apply { setText(text); setOnClickListener { action() } }
    private fun updateActions() {
        create.isEnabled = state.canEdit
        importButton.isEnabled = state.canEdit
        status.text = state.status?.let(::getText)
        if (state.library == AiSkillPageState.Library.READY) {
            for (index in 0 until rows.childCount) {
                (rows.getChildAt(index) as? MaterialButton)?.isEnabled = state.canEdit
            }
        }
    }
    override fun onStop() {
        started = false; session?.close(); session = null
        pendingSave = null
        main.removeCallbacks(readTimeout)
        state.cancelImport(timedOut = false)
        observer?.close(); observer = null; settingsObserver?.close(); settingsObserver = null
        editor?.dismiss(); editor = null; library = AiSkillLibrary(); pendingDraft = null; pendingUri = null
        rows.removeAllViews(); status.text = ""
        super.onStop()
    }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.clear() }
}

internal fun sameSkillContent(a: AiSkillLibrary, b: AiSkillLibrary): Boolean =
    a.skills.size == b.skills.size && a.skills.indices.all { index ->
        val first = a.skills[index]
        val second = b.skills[index]
        first.id == second.id && first.name == second.name && first.description == second.description &&
            first.instructions == second.instructions && first.requiredTools == second.requiredTools
    }
