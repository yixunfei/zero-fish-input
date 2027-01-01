package dev.zeroinput.ime.dictionaries

import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.children
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import dev.zeroinput.engine.dictionary.importer.PublicPinyin
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.ime.management.ManagementStatusView
import dev.zeroinput.ime.management.ManagementTaskRunner
import dev.zeroinput.ime.management.bindEditorActions
import dev.zeroinput.ime.management.setEditorSaving
import dev.zeroinput.userdata.DictionaryEdit
import dev.zeroinput.userdata.DictionaryWord

class DictionaryEntryActivity : AppCompatActivity() {
    private val graph by lazy { (application as ZeroInputApplication).graph }
    private val worker = BoundedExecutors.singleThread("dictionary-editor", 1)
    private val search by lazy { DictionaryEntrySearch(this, graph.publicDictionaries, graph.dictionaryEdits) }
    private lateinit var dictionaryId: String
    private lateinit var query: EditText
    private lateinit var rows: LinearLayout
    private lateinit var status: ManagementStatusView
    private var active = false
    private var busy = false
    private var mutating = false
    private val tasks by lazy { ManagementTaskRunner(worker, { runOnUiThread(it) },
        { active && !isFinishing && !isDestroyed }, ::setBusy, {
            rows.removeAllViews()
            val message = if (mutating) R.string.management_operation_failed else R.string.management_load_failed
            status.failure(message, ::refresh)
            android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
        }) }
    private var offset = 0
    private var changesOnly = false
    private var dialog: AlertDialog? = null
    private var revocationObserver: AutoCloseable? = null
    private var editEpoch = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dictionaryId = intent.getStringExtra(EXTRA_ID).orEmpty()
        if (!dictionaryId.matches(Regex("[a-z0-9_]{1,64}"))) { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(createContent())
    }

    private fun createContent() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(getColor(R.color.zero_surface))
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        addView(MaterialToolbar(this@DictionaryEntryActivity).apply {
            setTitle(R.string.dictionary_entries)
            setNavigationIcon(R.drawable.ic_arrow_back)
            navigationContentDescription = getString(R.string.navigate_up)
            setNavigationOnClickListener { finish() }
            menu.add(R.string.dictionary_add).apply {
                setIcon(R.drawable.ic_add)
                setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
                setOnMenuItemClickListener { edit(null); true }
            }
        })
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(16))
        }
        query = DictionaryEditorFields(this@DictionaryEntryActivity).field(R.string.dictionary_search_hint, 256).apply {
            setSingleLine(false)
            maxLines = 3
            setHorizontallyScrolling(false)
            imeOptions = imeOptions or android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            doAfterTextChanged {
                offset = 0
                if (busy && !mutating) {
                    cancel()
                    status.clear()
                }
            }
            setOnEditorActionListener { _, action, _ ->
                if (action == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                    offset = 0
                    refresh()
                    true
                } else false
            }
        }
        body.addView(LinearLayout(this@DictionaryEntryActivity).apply {
            isBaselineAligned = false
            addView(query, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button(R.string.dictionary_search) { offset = 0; refresh() })
        })
        body.addView(MaterialSwitch(this@DictionaryEntryActivity).apply {
            setText(R.string.dictionary_changes_only)
            setOnCheckedChangeListener { _, enabled -> changesOnly = enabled; offset = 0; refresh() }
        })
        status = ManagementStatusView(this@DictionaryEntryActivity)
        body.addView(status)
        rows = LinearLayout(this@DictionaryEntryActivity).apply { orientation = LinearLayout.VERTICAL }
        body.addView(rows)
        addView(ScrollView(this@DictionaryEntryActivity).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun refresh() {
        if (busy && mutating) return
        val text = query.text.toString().trim()
        val start = offset
        val onlyChanges = changesOnly
        runTask({ search.search(dictionaryId, text, start, onlyChanges) }) { page ->
            if (page.generation != graph.dictionaryEdits.generation()) {
                invalidatePage()
                return@runTask
            }
            if (editEpoch != page.generation) {
                dialog?.dismiss()
                dialog = null
                editEpoch = page.generation
            }
            rows.removeAllViews()
            page.entries.forEach { row ->
                val entry = row.entry
                val word = entry.replacement ?: requireNotNull(entry.original)
                rows.addView(TextView(this).apply {
                    this.text = getString(if (entry.replacement == null) R.string.dictionary_deleted_entry else R.string.dictionary_entry,
                        word.text, word.reading, word.weight)
                    textSize = 16f
                    minimumHeight = dp(64)
                    gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    isFocusable = true
                    filterTouchesWhenObscured = true
                    val background = android.util.TypedValue()
                    theme.resolveAttribute(android.R.attr.selectableItemBackground, background, true)
                    setBackgroundResource(background.resourceId)
                    setOnClickListener { edit(row, page.generation) }
                })
            }
            fun moveTo(next: Int) {
                offset = if (query.text.toString().trim() == text && changesOnly == onlyChanges) next else 0
                refresh()
            }
            if (start > 0) rows.addView(button(R.string.dictionary_previous) {
                moveTo((start - DictionaryEntrySearch.PAGE_SIZE).coerceAtLeast(0))
            })
            if (page.hasMore) rows.addView(button(R.string.dictionary_next) { moveTo(start + DictionaryEntrySearch.PAGE_SIZE) })
            rows.addView(TextView(this).apply { setText(R.string.dictionary_edit_notice) })
            status.show(if (page.entries.isEmpty()) getString(R.string.dictionary_no_entries)
                else getString(R.string.dictionary_result_count, start + 1, start + page.entries.size))
        }
    }

    private fun edit(row: DictionaryEntryRow?, expected: Long = editEpoch) {
        if (busy || !active || editEpoch != expected) return
        if (expected != graph.dictionaryEdits.generation()) {
            invalidatePage()
            return
        }
        val entry = row?.entry
        val displayed = row?.displayedEdit
        val initial = entry?.replacement ?: entry?.original
        val fields = DictionaryEditorFields(this)
        val text = fields.field(R.string.dictionary_word, 256, initial?.text.orEmpty())
        val reading = fields.field(R.string.dictionary_reading, 1024, initial?.reading.orEmpty())
        val weight = fields.field(R.string.dictionary_weight, 10, (initial?.weight ?: 1).toString()).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val form = LinearLayout(this).apply {
            id = R.id.management_editor_fields
            orientation = LinearLayout.VERTICAL
            addView(text); addView(reading); addView(weight)
        }
        val editor = MaterialAlertDialogBuilder(this).setTitle(R.string.dictionary_entries)
            .setView(ScrollView(this).apply { addView(form) }).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
        if (row != null) editor.setNeutralButton(R.string.delete, null)
        val shown = editor.create()
        dialog = shown
        if (displayed != null) form.addView(button(R.string.dictionary_undo_entry) {
            mutate(shown) { current -> graph.dictionaryEdits.undo(displayed, expected, current) }
        })
        shown.setOnDismissListener { text.text.clear(); reading.text.clear(); weight.text.clear() }
        shown.bindEditorActions {
            if (!fields.canSubmit()) return@bindEditorActions
            val replacement = validateEntry(text, reading, weight) ?: return@bindEditorActions
            val value = DictionaryEdit(dictionaryId, entry?.original, replacement)
            mutate(shown) { current -> graph.dictionaryEdits.save(value, expected, displayed, current) }
        }
        shown.show()
        if (row != null) shown.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            if (busy || !shown.isShowing || dialog !== shown) return@setOnClickListener
            shown.dismiss()
            confirmDelete(row, expected)
        }
    }

    private fun validateEntry(text: EditText, reading: EditText, weight: EditText): DictionaryWord? {
        listOf(text, reading, weight).forEach { it.error = null }
        fun reject(field: EditText, message: Int): DictionaryWord? {
            field.requestFocus()
            field.error = getString(message)
            return null
        }
        val word = text.text.toString().trim()
        if (!DictionaryWord.isValidText(word)) return reject(text, R.string.dictionary_word_invalid)
        val code = PublicPinyin.normalize(reading.text.toString())
        if (!DictionaryWord.isValidReading(code)) return reject(reading, R.string.dictionary_reading_invalid)
        val value = weight.text.toString().takeIf { it.length <= 10 }?.toIntOrNull()
        if (value == null || value < 0) return reject(weight, R.string.dictionary_weight_invalid)
        return DictionaryWord(word, code, value)
    }

    private fun confirmDelete(row: DictionaryEntryRow, expected: Long) {
        val entry = row.entry
        val shown = MaterialAlertDialogBuilder(this).setMessage(if (entry.original == null)
            R.string.dictionary_delete_added_confirm else R.string.dictionary_delete_entry_confirm)
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(R.string.delete, null).create()
        dialog = shown
        shown.bindEditorActions {
            mutate(shown) { current ->
                if (entry.original == null) graph.dictionaryEdits.undo(entry, expected, current)
                else graph.dictionaryEdits.save(entry.copy(replacement = null), expected, row.displayedEdit, current)
            }
        }
        shown.show()
    }

    private fun setBusy(value: Boolean) {
        busy = value
        if (!mutating) return
        val shown = dialog?.takeIf { it.isShowing } ?: return
        val fields = shown.findViewById<LinearLayout>(R.id.management_editor_fields)
        if (fields == null) {
            shown.setCancelable(!value)
            shown.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = !value
            shown.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = !value
        } else {
            shown.setEditorSaving(value)
            shown.getButton(AlertDialog.BUTTON_NEUTRAL).isEnabled = !value
            fields.children.filterIsInstance<MaterialButton>().forEach { it.isEnabled = !value }
        }
    }

    private fun mutate(submittedDialog: AlertDialog, operation: (() -> Boolean) -> Unit) {
        if (busy || dialog !== submittedDialog || !submittedDialog.isShowing) return
        runTask(operation, mutation = true) {
            submittedDialog.dismiss()
            if (dialog === submittedDialog) dialog = null
            offset = 0
            refresh()
        }
    }

    private fun <T> runTask(work: (() -> Boolean) -> T, mutation: Boolean = false, complete: (T) -> Unit) {
        if (busy && mutating) return
        cancel()
        mutating = mutation
        rows.removeAllViews()
        status.loading()
        tasks.execute(work, complete)
    }

    private fun button(label: Int, action: () -> Unit) = MaterialButton(this).apply {
        setText(label); isAllCaps = false; minHeight = dp(48); setOnClickListener { action() }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun cancel() { tasks.cancel() }
    private fun invalidatePage() {
        cancel()
        editEpoch = graph.dictionaryEdits.generation()
        dialog?.dismiss()
        dialog = null
        rows.removeAllViews()
        query.text.clear()
        offset = 0
        refresh()
    }

    override fun onStart() {
        super.onStart()
        active = true
        editEpoch = graph.dictionaryEdits.generation()
        revocationObserver = graph.addPersonalizationListener {
            runOnUiThread {
                if (revocationObserver != null && editEpoch != graph.dictionaryEdits.generation()) {
                    invalidatePage()
                }
            }
        }
        if (::query.isInitialized) refresh()
    }
    override fun onStop() {
        active = false
        revocationObserver?.close(); revocationObserver = null
        cancel(); dialog?.dismiss(); dialog = null
        if (::rows.isInitialized) { rows.removeAllViews(); query.text.clear(); offset = 0 }
        super.onStop()
    }
    override fun onDestroy() { tasks.close(); worker.shutdownNow(); super.onDestroy() }
    companion object { const val EXTRA_ID = "dictionary_id" }
}
