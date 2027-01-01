package dev.zeroinput.ime.ai

import android.os.Handler
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ai.api.*
import dev.zeroinput.ime.R
import dev.zeroinput.ime.management.setEditorSaving
import dev.zeroinput.ime.ui.hasRejectedEdit
import dev.zeroinput.ime.ui.limitAiDraft
import dev.zeroinput.userdata.AiConnectionRepository
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/** Private connection CRUD and explicit metadata review; nothing connects on navigation or Save. */
internal class AiConnectionsDialog(private val activity: AppCompatActivity, private val repository: AiConnectionRepository,
    private val persistence: Executor, private val worker: Executor, private val data: AiDataGeneration,
    private val revisions: AiDataGeneration, private val main: Handler, private val allowed: () -> Boolean,
    private val networkAllowed: () -> Boolean, private val changing: () -> Unit,
    private val apply: (AiRemoteTools, Set<String>) -> Boolean,
    private val transport: AiRemoteTransport = AiRemoteHttpsTransport(),
    private val selectedToolCount: () -> Int = { 0 }) : AutoCloseable {
    private val closed = AtomicBoolean()
    private val ownerData = data.current()
    private var library = AiConnectionLibrary()
    private var busy = true
    private var cancel: AiRemoteCancellation? = null
    private var bundle: AiRemoteTools? = null
    private var bundleRevision = -1L
    private var editor: AlertDialog? = null
    private var editorResult: ((Result<AiConnectionLibrary>) -> Unit)? = null
    private val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; privateView(this) }
    private val status = TextView(activity)
    private val session = AiLibrarySession<AiConnectionLibrary>(persistence, data, { main.post(it) }, ::loaded)
    private val dialog = MaterialAlertDialogBuilder(activity).setTitle(R.string.ai_remote_title)
        .setView(ScrollView(activity).apply { addView(rows); privateView(this) })
        .setNegativeButton(R.string.cancel, null).create()
    private val timeout = Runnable { cancel?.cancel(); cancel = null; bundle?.close(); bundle = null; busy = false; render(); status.setText(R.string.ai_remote_failed) }

    fun show() {
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { close() }; dialog.show()
        session.run { repository.read(it) }
    }
    private fun live() = !closed.get() && data.isCurrent(ownerData) && allowed()
    private fun loaded(result: Result<AiConnectionLibrary>) {
        if (!live()) { close(); return }
        busy = false
        val finishEdit = editorResult
        editorResult = null
        result.fold({ library = it; render() }, { failure ->
            if (failure is AiLibraryNotSaved) {
                render()
                if (finishEdit == null) status.setText(R.string.ai_library_not_saved)
            } else {
                rows.removeAllViews()
                rows.addView(status)
                status.setText(R.string.ai_library_failed)
                rows.addView(button(R.string.ai_library_retry) {
                    if (live() && !busy) {
                        busy = true
                        session.run { repository.read(it) }
                    }
                })
            }
        })
        finishEdit?.invoke(result)
    }
    private fun render() {
        rows.removeAllViews()
        rows.addView(TextView(activity).apply { setText(R.string.ai_remote_notice) }); rows.addView(status)
        status.text = ""
        if (library.connections.size < 8) {
            rows.addView(button(R.string.ai_remote_add_mcp) { edit(null, AiConnectionKind.MCP) })
            rows.addView(button(R.string.ai_remote_add_search) { edit(null, AiConnectionKind.BRAVE) })
        }
        library.connections.forEach { connection ->
            rows.addView(TextView(activity).apply { text = connection.name; textSize = 18f })
            rows.addView(TextView(activity).apply { text = connection.endpoint })
            rows.addView(button(if (connection.kind == AiConnectionKind.MCP) R.string.ai_remote_connect else R.string.ai_remote_select_search) { connect(connection) })
            rows.addView(button(R.string.ai_library_edit) { edit(connection, connection.kind) })
            rows.addView(button(R.string.ai_library_delete) { delete(connection) })
        }
    }
    private fun edit(existing: AiConnection?, kind: AiConnectionKind) {
        if (!live() || busy) return
        val fields = LinearLayout(activity).apply {
            id = R.id.management_editor_fields
            orientation = LinearLayout.VERTICAL; privateView(this); setPadding(24, 8, 24, 8)
        }
        val name = field(R.string.ai_remote_name, 64, existing?.name.orEmpty())
        val endpoint = field(R.string.ai_remote_endpoint, 2_048, existing?.endpoint ?: if (kind == AiConnectionKind.BRAVE) AiConnection.BRAVE_ENDPOINT else "")
        endpoint.isEnabled = kind == AiConnectionKind.MCP
        val token = field(R.string.ai_remote_token, 4_096, existing?.token.orEmpty()).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val error = TextView(activity).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        listOf(name, endpoint, token, error).forEach(fields::addView)
        val scroll = ScrollView(activity).apply { addView(fields) }
        editor = MaterialAlertDialogBuilder(activity).setTitle(R.string.ai_remote_title).setView(scroll)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ai_library_save, null).create().also { edit ->
                edit.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE); edit.show()
                val submit = edit.getButton(AlertDialog.BUTTON_POSITIVE)
                edit.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { if (it.isEnabled) edit.dismiss() }
                fun showError(label: Int) {
                    error.setText(label)
                    scroll.post { if (edit.isShowing) scroll.fullScroll(View.FOCUS_DOWN) }
                }
                submit.setOnClickListener {
                    if (!live() || busy || !submit.isEnabled || !edit.isShowing) return@setOnClickListener
                    listOf(name, endpoint, token).firstOrNull(EditText::hasRejectedEdit)?.let {
                        it.requestFocus()
                        return@setOnClickListener
                    }
                    val value = runCatching {
                        AiConnection(existing?.id ?: UUID.randomUUID().toString(), name.text.toString().trim(), kind,
                            endpoint.text.toString().trim(), token.text.toString().trim()).also { AiRemotePolicy.endpoint(it.endpoint) }
                    }.getOrNull()
                    if (value == null) {
                        showError(R.string.ai_remote_invalid)
                        return@setOnClickListener
                    }
                    edit.setEditorSaving(true)
                    error.text = ""
                    editorResult = { result ->
                        if (result.isSuccess) edit.dismiss() else {
                            val retry = result.exceptionOrNull() is AiLibraryNotSaved
                            edit.setEditorSaving(false)
                            submit.setText(R.string.ai_library_save)
                            endpoint.isEnabled = retry && kind == AiConnectionKind.MCP
                            if (!retry) { name.isEnabled = false; token.isEnabled = false; submit.isEnabled = false }
                            showError(if (retry) R.string.ai_library_not_saved else R.string.ai_library_save_conflict)
                        }
                    }
                    save(library.connections.filterNot { it.id == value.id } + value)
                }
                edit.setOnDismissListener {
                    name.text?.clear(); endpoint.text?.clear(); token.text?.clear()
                    if (editor === edit) editor = null
                }
            }
    }
    private fun delete(connection: AiConnection) {
        if (!live() || busy) return
        editor = MaterialAlertDialogBuilder(activity).setTitle(R.string.ai_remote_delete)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.ai_library_delete) { _, _ ->
                if (live() && !busy) save(library.connections.filterNot { it.id == connection.id })
            }.create().also { it.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE); it.show() }
    }
    private fun save(connections: List<AiConnection>) {
        changing(); revisions.invalidate(); bundle?.close(); bundle = null; busy = true; render()
        val expected = library.revision; val value = AiConnectionLibrary(connections = connections)
        session.write(expected, value, repository::read, repository::write, { it.revision }) { actual, intended ->
            actual.connections.size == intended.connections.size && actual.connections.indices.all { index ->
                val a = actual.connections[index]
                val b = intended.connections[index]
                a.id == b.id && a.name == b.name && a.kind == b.kind && a.endpoint == b.endpoint && a.token == b.token
            }
        }
    }
    private fun connect(connection: AiConnection) {
        if (!live() || busy || !networkAllowed()) { status.setText(R.string.ai_remote_network_off); return }
        changing(); bundle?.close(); bundle = null
        busy = true; render(); status.setText(R.string.ai_remote_loading)
        val currentData = data; val dataToken = ownerData; val closedFlag = closed
        val revision = revisions.current(); val revisionSource = revisions
        bundleRevision = revision
        val cancellation = AiRemoteCancellation { !closedFlag.get() && currentData.isCurrent(dataToken) && revisionSource.isCurrent(revision) }
        cancel = cancellation; main.postDelayed(timeout, 120_000)
        val weak = WeakReference(this); val handler = main; val network = transport; val executor = worker
        try {
            worker.execute {
                val result = runCatching { AiRemoteTools.connect(connection, network, executor, cancellation) }
                if (!handler.post { weak.get()?.connected(cancellation, result) ?: result.getOrNull()?.close() }) result.getOrNull()?.close()
            }
        } catch (_: RejectedExecutionException) { connected(cancellation, Result.failure(IllegalStateException("Remote worker unavailable"))) }
    }
    private fun connected(owner: AiRemoteCancellation, result: Result<AiRemoteTools>) {
        if (cancel !== owner || !live() || !networkAllowed() || !owner.live()) { result.getOrNull()?.close(); return }
        main.removeCallbacks(timeout); cancel = null; busy = false
        result.fold({ bundle = it; review(it) }, { render(); status.setText(R.string.ai_remote_failed) })
    }
    private fun review(value: AiRemoteTools) {
        rows.removeAllViews(); rows.addView(status)
        val summary = activity.getString(R.string.ai_remote_review, value.connection.name, value.definitions.size, value.unsupported)
        status.text = summary
        val selected = linkedSetOf<String>()
        value.definitions.forEach { definition ->
            rows.addView(CheckBox(activity).apply {
                text = definition.title; isSaveEnabled = false
                setOnCheckedChangeListener { box, checked ->
                    if (busy || bundle !== value) {
                        box.isChecked = definition.id in selected
                        return@setOnCheckedChangeListener
                    }
                    if (checked && !hasToolCapacity(selectedToolCount(), selected.size + 1)) {
                        box.isChecked = false
                        status.text = activity.getString(R.string.ai_task_tool_limit, AiToolRequest.MAX_TOOLS)
                        status.requestRectangleOnScreen(android.graphics.Rect(0, 0, status.width, status.height), true)
                        return@setOnCheckedChangeListener
                    }
                    status.text = summary
                    if (checked) selected += definition.id else selected -= definition.id
                }
            })
            rows.addView(TextView(activity).apply { text = activity.getString(R.string.ai_remote_definition, definition.description, definition.schema) })
        }
        rows.addView(button(R.string.ai_remote_apply) { applyReviewed(value, selected.toSet()) })
    }
    private fun setReviewBusy(value: Boolean) {
        busy = value
        for (index in 0 until rows.childCount) {
            val item = rows.getChildAt(index)
            if (item is CheckBox || item is MaterialButton) item.isEnabled = !value
        }
    }
    private fun applyReviewed(value: AiRemoteTools, selected: Set<String>) {
        if (!live() || busy || bundle !== value || selected.isEmpty() || !networkAllowed() || !revisions.isCurrent(bundleRevision)) return
        setReviewBusy(true)
        val expected = library.revision
        val weak = WeakReference(this); val repository = repository; val handler = main
        val flag = closed; val dataSource = data; val token = ownerData
        try {
            persistence.execute {
                val fresh = runCatching {
                    repository.read { !flag.get() && dataSource.isCurrent(token) }.revision == expected
                }.getOrNull()
                handler.post { weak.get()?.completeReview(value, selected, fresh) }
            }
        } catch (_: RejectedExecutionException) { setReviewBusy(false); status.setText(R.string.ai_remote_failed) }
    }
    private fun completeReview(value: AiRemoteTools, selected: Set<String>, fresh: Boolean?) {
        if (bundle !== value) return
        if (!live()) { close(); return }
        busy = false
        if (networkAllowed() && revisions.isCurrent(bundleRevision)) {
            if (fresh == null) {
                setReviewBusy(false)
                status.setText(R.string.ai_library_failed)
                return
            }
            if (fresh && apply(value, selected)) {
                bundle = null
                close()
                return
            }
        }
        value.close()
        bundle = null
        render()
        status.setText(R.string.ai_remote_failed)
    }
    private fun field(hint: Int, limit: Int, value: String) = EditText(activity).apply {
        setHint(hint); setText(value); isSingleLine = true; limitAiDraft(limit); privateView(this)
        imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
    }
    private fun button(label: Int, action: () -> Unit) = MaterialButton(activity).apply {
        setText(label); isEnabled = !busy; setOnClickListener { action() }
    }
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        main.removeCallbacks(timeout); cancel?.cancel(); cancel = null; bundle?.close(); bundle = null
        session.close(); editorResult = null; editor?.dismiss(); editor = null; library = AiConnectionLibrary(); rows.removeAllViews(); dialog.dismiss()
    }
    private fun privateView(view: View) {
        view.isSaveEnabled = false; view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= 30) view.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
    }
}
