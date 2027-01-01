package dev.zeroinput.ime.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dev.zeroinput.ime.management.UncertainBackupWrite
import dev.zeroinput.ime.management.writeNewBackup
import dev.zeroinput.userdata.MAX_LEXICON_BACKUP_BYTES
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import android.text.Editable
import android.text.TextWatcher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.forEach
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ime.R
import dev.zeroinput.ime.launchSystemPage
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.ime.management.ManagementStatusView
import dev.zeroinput.ime.management.ManagementTaskRunner
import dev.zeroinput.ime.management.setEditorSaving
import dev.zeroinput.ime.management.ImportDocument
import dev.zeroinput.userdata.UserTerm
import dev.zeroinput.userdata.UserDictionaryException
import dev.zeroinput.userdata.UserDictionaryFailure

class UserDictionaryActivity : AppCompatActivity() {
    private val graph by lazy { (application as ZeroInputApplication).graph }
    private val worker = BoundedExecutors.singleThread(
        name = "zeroinput-user-dictionary",
        queueCapacity = 8,
    )
    private val adapter = UserDictionaryAdapter(onEdit = ::showEditDialog, onDelete = ::confirmDelete)
    private var phraseDialog: androidx.appcompat.app.AlertDialog? = null
    private lateinit var toolbar: MaterialToolbar
    private var busy = false
    private var active = false
    private var pageGeneration = 0L
    private var revocationObserver: AutoCloseable? = null
    private var thresholdObserver: AutoCloseable? = null
    private lateinit var status: ManagementStatusView
    private var loadingRevision: Long? = null
    private val tasks by lazy { ManagementTaskRunner(worker, { runOnUiThread(it) },
        { active && !isFinishing && !isDestroyed }, ::setBusy, { finishOperation { showFailure(it) } }) }
    private lateinit var searchField: EditText
    private val searchRefresh = Runnable { refresh() }
    private var searchRevision = 0L
    private var searchPending = false
    private var pageOffset = 0
    private var hasMore = false
    private lateinit var previousPage: com.google.android.material.button.MaterialButton
    private lateinit var nextPage: com.google.android.material.button.MaterialButton
    private lateinit var promotionThreshold: com.google.android.material.button.MaterialButton

    class TransferState : ViewModel() {
        var exportGeneration: Long? = null
        var importGeneration: Long? = null
        var writing = false
        var interrupted = false
        var importing = false
        var importUncertain = false
    }
    private val transfer by lazy { ViewModelProvider(this)[TransferState::class.java] }

    private val exporter = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val expected = transfer.exportGeneration
        transfer.exportGeneration = null
        if (uri == null) return@registerForActivityResult
        if (expected == null || expected != graph.userLexicon.generation()) {
            showMessage(R.string.user_dictionary_export_expired)
        } else {
            status.clear()
            transfer.writing = true
            runOperation({ current -> exportTo(uri, expected, current) }) {
                transfer.writing = false
                showMessage(R.string.user_dictionary_exported)
                refresh()
            }
        }
    }

    private val importer = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val expected = transfer.importGeneration
        transfer.importGeneration = null
        if (uri == null) return@registerForActivityResult
        if (expected == null || expected != graph.userLexicon.generation()) {
            showMessage(R.string.user_dictionary_import_expired)
            return@registerForActivityResult
        }
        transfer.importing = true
        runOperation(
            operation = { current ->
                val lexicon = graph.userLexicon
                val active = { current() && expected == lexicon.generation() }
                check(active())
                val input = ImportDocument.selected(applicationContext.contentResolver, uri)
                val bytes = try {
                    input.readBoundedBytesAndClose(MAX_LEXICON_BACKUP_BYTES, active)
                } catch (_: BoundedInputTooLargeException) {
                    throw UserDictionaryException(UserDictionaryFailure.IMPORT_TOO_LARGE)
                }
                try {
                    lexicon.importEncrypted(bytes, replace = false, expected = expected, isCurrent = current)
                } finally {
                    bytes.fill(0)
                }
            },
            onSuccess = {
                transfer.importing = false
                Toast.makeText(this, resources.getQuantityString(R.plurals.user_dictionary_imported, it, it), Toast.LENGTH_SHORT).show()
                refresh()
            },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState?.getBoolean(IMPORT_UNCERTAIN) == true) transfer.importUncertain = true
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(createContent())
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(IMPORT_UNCERTAIN, transfer.importing || transfer.importUncertain)
    }

    override fun onStart() {
        super.onStart()
        active = true
        pageGeneration = graph.userLexicon.generation()
        revocationObserver = graph.addPersonalizationListener {
            runOnUiThread { if (active) retireClearedPage() }
        }
        thresholdObserver = graph.settings.observePersonalPromotionThreshold { if (active) renderThreshold() }
        renderThreshold()
        reloadPage()
    }

    override fun onStop() {
        active = false
        revocationObserver?.close()
        revocationObserver = null
        thresholdObserver?.close()
        thresholdObserver = null
        retirePage()
        status.clear()
        super.onStop()
    }

    // A completed search may reach the main queue before the application posts its clear notification.
    private fun retireClearedPage(): Boolean {
        val current = graph.userLexicon.generation()
        if (current == pageGeneration) return false
        pageGeneration = current
        retirePage()
        reloadPage()
        return true
    }

    private fun reloadPage() {
        if (transfer.interrupted) {
            transfer.interrupted = false
            reportUncertainExport()
        }
        if (transfer.importUncertain) {
            transfer.importUncertain = false
            status.warnUntilReload(R.string.user_dictionary_import_uncertain, ::refresh)
            showMessage(R.string.user_dictionary_import_uncertain)
        }
        refresh()
    }

    private fun retirePage() {
        if (transfer.writing) {
            transfer.interrupted = true
            transfer.writing = false
        }
        if (transfer.importing) {
            transfer.importUncertain = true
            transfer.importing = false
        }
        tasks.cancel()
        phraseDialog?.dismiss()
        phraseDialog = null
        adapter.submit(emptyList())
        pageOffset = 0
        hasMore = false
        searchPending = false
        searchField.text.clear()
        searchField.removeCallbacks(searchRefresh)
        updatePaging()
    }

    override fun onDestroy() {
        tasks.close()
        phraseDialog?.dismiss()
        phraseDialog = null
        searchField.removeCallbacks(searchRefresh)
        adapter.submit(emptyList())
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun createContent() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        toolbar = createToolbar()
        addView(toolbar)
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; isSaveEnabled = false }
        promotionThreshold = com.google.android.material.button.MaterialButton(context).apply {
            minHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener { showThresholdDialog() }
        }
        body.addView(promotionThreshold)
        // The picker request can survive recreation. Private query text stays in this view only.
        searchField = dictionaryField(R.string.user_dictionary_search, maxLength = 64, maxLines = 3).apply {
            setSingleLine(false)
            maxLines = 3
            setHorizontallyScrolling(false)
            imeOptions = imeOptions or android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, action, _ ->
                if (action == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                    removeCallbacks(searchRefresh)
                    refresh()
                    true
                } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchRevision++
                    if (busy && loadingRevision == null) searchPending = true
                    pageOffset = 0
                    hasMore = false
                    updatePaging()
                    adapter.submit(emptyList())
                    removeCallbacks(searchRefresh)
                    postDelayed(searchRefresh, SEARCH_DELAY_MS)
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        body.addView(searchField)
        status = ManagementStatusView(context)
        body.addView(status)
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        body.addView(RecyclerView(this@UserDictionaryActivity).apply {
            layoutManager = LinearLayoutManager(this@UserDictionaryActivity)
            adapter = this@UserDictionaryActivity.adapter
            itemAnimator = null
            isSaveEnabled = false
            isNestedScrollingEnabled = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        body.addView(createPaging())
        addView(androidx.core.widget.NestedScrollView(context).apply { addView(body) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun createPaging() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        previousPage = pageButton(R.string.user_dictionary_previous, -SEARCH_LIMIT)
        nextPage = pageButton(R.string.user_dictionary_next, SEARCH_LIMIT)
        addView(previousPage)
        addView(nextPage)
    }

    private fun pageButton(label: Int, step: Int) = com.google.android.material.button.MaterialButton(this).apply {
        setText(label)
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        minHeight = dp(48)
        setOnClickListener {
            if (!busy) {
                pageOffset = (pageOffset + step).coerceAtLeast(0)
                searchRevision++
                refresh()
            }
        }
    }

    private fun createToolbar() = MaterialToolbar(this).apply {
        title = getString(R.string.setting_user_phrases)
        setNavigationIcon(R.drawable.ic_arrow_back)
        navigationContentDescription = getString(R.string.navigate_up)
        setNavigationOnClickListener { finish() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56))
        menu.add(0, MENU_ADD, 0, R.string.user_dictionary_add).apply {
            setIcon(R.drawable.ic_add)
            setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM)
        }
        menu.add(0, MENU_IMPORT, 1, R.string.user_dictionary_import)
        menu.add(0, MENU_EXPORT, 2, R.string.user_dictionary_export)
        setOnMenuItemClickListener {
            if (active && !busy && !retireClearedPage()) when (it.itemId) {
                MENU_ADD -> showAddDialog()
                MENU_IMPORT -> confirmImport()
                MENU_EXPORT -> confirmExport()
            }
            true
        }
    }

    private fun confirmExport() = confirmTransfer(UserDictionaryTransferDialogs::export, ::launchExport)

    private fun launchExport() {
        transfer.exportGeneration = pageGeneration
        launchSystemPage(onFailure = { transfer.exportGeneration = null }) {
            exporter.launch("zeroinput-phrases.zlex")
        }
    }

    private fun confirmImport() = confirmTransfer(UserDictionaryTransferDialogs::import) {
        transfer.importGeneration = pageGeneration
        launchSystemPage(onFailure = { transfer.importGeneration = null }) {
            importer.launch(arrayOf("application/octet-stream", "application/x-zeroinput-lexicon"))
        }
    }

    private fun confirmTransfer(
        create: (android.content.Context, () -> Unit) -> androidx.appcompat.app.AlertDialog,
        launch: () -> Unit,
    ) {
        val expected = pageGeneration
        lateinit var dialog: androidx.appcompat.app.AlertDialog
        dialog = create(this) {
            if (active && phraseDialog === dialog && expected == pageGeneration && !retireClearedPage()) launch()
        }
        phraseDialog = dialog
        dialog.show()
    }

    private fun exportTo(uri: Uri, expected: Long, current: () -> Boolean) {
        val lexicon = graph.userLexicon
        val resolver = applicationContext.contentResolver
        val bytes = lexicon.exportEncrypted(expected, current)
        writeNewBackup(resolver, uri, bytes) { current() && expected == lexicon.generation() }
    }

    private fun showAddDialog() = showPhraseEditor(null)

    private fun showEditDialog(term: UserTerm) = showPhraseEditor(term)

    private fun showPhraseEditor(term: UserTerm?) {
        if (!active || busy || retireClearedPage()) return
        val expected = pageGeneration
        phraseDialog = UserPhraseEditor.show(this, term, { busy }) { edit, dialog ->
            if (!active || phraseDialog !== dialog || retireClearedPage()) return@show
            graph.personalization.invalidatePendingWrites()
            runOperation({ current ->
                if (term == null) graph.userLexicon.addPhrase(edit.shortcut, edit.value, edit.language, edit.weight, expected, current)
                else graph.userLexicon.updatePhrase(term, edit.shortcut, edit.value, edit.language, edit.weight, expected, current)
            }) {
                dialog.dismiss()
                refresh()
            }
        }
    }
    private fun showThresholdDialog() {
        phraseDialog = PersonalRankingSettings.show(this, graph.settings, ::renderThreshold)
    }

    private fun renderThreshold() {
        promotionThreshold.text = getString(R.string.user_dictionary_threshold_value,
            graph.settings.personalPromotionThreshold)
    }

    private fun dictionaryField(hint: Int, maxLength: Int, maxLines: Int) =
        UserPhraseEditor.field(this, hint, maxLength, maxLines)

    private fun confirmDelete(term: UserTerm) {
        if (!active || busy || retireClearedPage()) return
        val expected = pageGeneration
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.user_dictionary_delete)
            .setMessage(term.value)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { source, _ ->
                if (!active || phraseDialog !== source || retireClearedPage()) return@setPositiveButton
                graph.personalization.invalidatePendingWrites()
                runOperation({ current -> graph.userLexicon.remove(term, expected, current) }) { removed ->
                    if (removed) refresh() else showFailure(UserDictionaryException(UserDictionaryFailure.ENTRY_CHANGED))
                }
            }
            .create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        phraseDialog = dialog
        dialog.show()
    }

    private fun refresh() {
        if (!active) return
        if (busy) { searchPending = true; return }
        searchField.removeCallbacks(searchRefresh)
        searchPending = false
        val prefix = searchField.text.toString()
        val revision = searchRevision
        val offset = pageOffset
        adapter.submit(emptyList())
        status.loading()
        runOperation({ graph.userLexicon.searchPage(prefix, offset = offset, limit = SEARCH_LIMIT) }, listRead = true) {
            if (revision == searchRevision) {
                adapter.submit(it.items)
                hasMore = it.hasMore
                status.show(when {
                    graph.userLexicon.lastWriteFailure() == UserDictionaryFailure.CAPACITY_EXCEEDED ->
                        getString(R.string.user_dictionary_full)
                    it.items.isNotEmpty() -> getString(R.string.user_dictionary_page_range, offset + 1, offset + it.items.size)
                    offset > 0 -> getString(R.string.user_dictionary_page_empty)
                    prefix.isNotBlank() -> getString(R.string.user_dictionary_no_matches)
                    else -> getString(R.string.user_dictionary_empty)
                })
                updatePaging()
            }
        }
    }

    private fun <T> runOperation(operation: (() -> Boolean) -> T, listRead: Boolean = false, onSuccess: (T) -> Unit) {
        loadingRevision = searchRevision.takeIf { listRead }
        tasks.execute(operation) { finishOperation { onSuccess(it) } }
    }

    private fun finishOperation(deliver: () -> Unit) {
        if (retireClearedPage()) return
        deliver()
        if (searchPending && !busy) refresh()
    }

    private fun setBusy(value: Boolean) {
        busy = value
        if (loadingRevision == null) phraseDialog?.setEditorSaving(value)
        toolbar.menu.forEach { it.isEnabled = !value }
        updatePaging()
    }

    private fun updatePaging() {
        previousPage.isEnabled = !busy && pageOffset > 0
        nextPage.isEnabled = !busy && hasMore
    }

    private fun reportUncertainExport() {
        status.warnUntilReload(R.string.user_dictionary_export_uncertain, ::refresh)
        showMessage(R.string.user_dictionary_export_uncertain)
    }

    private fun showFailure(error: Throwable) {
        val loadingList = loadingRevision != null
        if (loadingList && loadingRevision != searchRevision) return
        transfer.writing = false
        transfer.importing = false
        if (error is UncertainBackupWrite) {
            reportUncertainExport()
            return
        }
        val failure = (error as? UserDictionaryException)?.failure
        val resource = when (failure) {
            UserDictionaryFailure.ENTRY_CHANGED -> R.string.user_dictionary_entry_changed
            UserDictionaryFailure.CAPACITY_EXCEEDED -> R.string.user_dictionary_full
            UserDictionaryFailure.IMPORT_TOO_LARGE -> R.string.user_dictionary_too_large
            UserDictionaryFailure.INVALID_FORMAT -> R.string.user_dictionary_invalid
            UserDictionaryFailure.WRITE_FAILED -> R.string.user_dictionary_write_failed
            null -> if (loadingList) R.string.management_load_failed else R.string.management_operation_failed
        }
        if (loadingList || failure == UserDictionaryFailure.ENTRY_CHANGED) {
            adapter.submit(emptyList())
            hasMore = false
            updatePaging()
        }
        if (!loadingList && searchPending) status.warnUntilReload(resource, ::refresh)
        else status.failure(resource, ::refresh)
        showMessage(resource)
    }

    private fun showMessage(resource: Int) = Toast.makeText(this, resource, Toast.LENGTH_LONG).show()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val MENU_ADD = 1
        const val MENU_IMPORT = 2
        const val MENU_EXPORT = 3
        const val SEARCH_LIMIT = 50
        const val SEARCH_DELAY_MS = 220L
        const val IMPORT_UNCERTAIN = "user_dictionary_import_uncertain"
    }
}
