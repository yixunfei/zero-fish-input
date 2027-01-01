package dev.zeroinput.ime.expressions

import dev.zeroinput.ime.management.writeNewBackup
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.forEach
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.ConcatAdapter
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ime.R
import dev.zeroinput.ime.launchSystemPage
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.ime.management.ManagementStatusView
import dev.zeroinput.ime.management.ManagementTaskRunner
import dev.zeroinput.ime.management.ImportDocument
import dev.zeroinput.ime.settings.BoundedInputTooLargeException
import dev.zeroinput.ime.settings.readBoundedBytesAndClose
import dev.zeroinput.ime.ui.EmojiCatalog
import dev.zeroinput.userdata.ExpressionException
import dev.zeroinput.userdata.ExpressionFailure
import dev.zeroinput.userdata.PersonalExpression

open class ExpressionManagerActivity : AppCompatActivity() {
    private val graph by lazy { (application as ZeroInputApplication).graph }
    protected open val repository: dev.zeroinput.userdata.PersonalExpressionRepository get() = graph.expressions
    private val worker = BoundedExecutors.singleThread("zeroinput-expressions", 2)
    private val tasks by lazy { ManagementTaskRunner(worker, { runOnUiThread(it) },
        { foreground && !isFinishing && !isDestroyed }, ::setBusy, ::showFailure) }
    private val adapter = ExpressionManagerAdapter(::edit, ::confirmDelete)
    private var form: ExpressionEditorDialog? = null
    private var formGeneration = 0L
    private var refreshAfterEdit = false
    private var confirmation: AlertDialog? = null
    private var observer: AutoCloseable? = null
    private val libraryChanged: () -> Unit = { runOnUiThread { if (foreground) onLibraryChanged() } }
    private var catalogPreparation: java.io.Closeable? = null
    private var catalogReady: Boolean? = null
    private lateinit var toolbar: MaterialToolbar
    private lateinit var status: ManagementStatusView
    private var loadingList = false
    private var busy = false
    private var foreground = false
    private data class PendingEdit(val id: String, val generation: Long)
    private var requestedEdit: PendingEdit? = null
    private data class PendingImport(val source: Uri, val generation: Long)
    private var importGeneration: Long? = null
    private var pendingImport: PendingImport? = null
    private var importInterrupted = false
    private var importingGeneration: Long? = null
    private var importUncertain = false
    private var refreshAfterImport = false
    private var pendingExportUri: Uri? = null
    private var exportInFlight = false
    private var exportInterrupted = false
    private var exportRequested = false
    private var exportGeneration: Long? = null

    private val exporter = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (!exportRequested) {
            if (uri != null) { exportInterrupted = true; if (foreground) reportInterruptedExport() }
            return@registerForActivityResult
        }
        exportRequested = false
        if (uri != null && exportGeneration == repository.generation()) pendingExportUri = uri
        else if (uri != null) { exportInterrupted = true; if (foreground) reportInterruptedExport() }
        drainPendingDocuments()
    }

    private val importer = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        val expected = importGeneration ?: return@registerForActivityResult
        importGeneration = null
        if (uri != null) pendingImport = PendingImport(uri, expected)
        drainPendingDocuments()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(null)
        exportInterrupted = savedInstanceState?.getBoolean(EXPORT_INTERRUPTED) == true
        importInterrupted = savedInstanceState?.getBoolean(IMPORT_INTERRUPTED) == true
        importUncertain = savedInstanceState?.getBoolean(IMPORT_UNCERTAIN) == true
        prepareCatalog()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        requestedEdit = intent.getStringExtra(EDIT_ID)?.takeIf { it.length == 36 }
            ?.let { PendingEdit(it, repository.generation()) }
        intent.removeExtra(EDIT_ID)
        setContentView(content())
        observer = graph.observeExpressions(libraryChanged)
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        reportInterruptedTransfers()
        if (importInterrupted) {
            importInterrupted = false
            Toast.makeText(this, R.string.expression_import_interrupted, Toast.LENGTH_LONG).show()
        }
        if (pendingExportUri != null || pendingImport != null) drainPendingDocuments() else refresh()
    }

    override fun onPause() {
        foreground = false
        retireContent()
        status.clear()
        super.onPause()
    }

    private fun onLibraryChanged() {
        val generation = repository.generation()
        if (importingGeneration == generation) {
            if (!refreshAfterImport) adapter.submit(emptyList())
            refreshAfterImport = true
        } else if (requestedEdit?.generation == generation) {
            // A pending read already retries if its revision changed before delivery.
            refresh()
        } else if (form?.dialog?.isShowing == true && formGeneration == generation) {
            // An unrelated write must not disable the fields or cancel an in-flight save.
            // Keep the originally displayed entry for the repository's conflict check.
            if (!refreshAfterEdit) adapter.submit(emptyList())
            refreshAfterEdit = true
        } else {
            reloadLibrary()
        }
    }

    private fun reloadLibrary() {
        retireContent()
        reportInterruptedTransfers()
        refresh()
    }

    private fun retireContent() {
        if (exportInFlight) { exportInFlight = false; exportInterrupted = true }
        if (importingGeneration != null) { importingGeneration = null; importUncertain = true }
        refreshAfterImport = false
        tasks.cancel()
        refreshAfterEdit = false
        form?.dialog?.dismiss()
        form = null
        confirmation?.dismiss()
        confirmation = null
        adapter.submit(emptyList())
        requestedEdit = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.clear()
        outState.putBoolean(EXPORT_INTERRUPTED, exportRequested || exportInFlight ||
            pendingExportUri != null || exportInterrupted)
        outState.putBoolean(IMPORT_INTERRUPTED, importGeneration != null || pendingImport != null || importInterrupted)
        outState.putBoolean(IMPORT_UNCERTAIN, importingGeneration != null || importUncertain)
    }

    override fun onDestroy() {
        pendingExportUri = null
        importGeneration = null
        pendingImport = null
        catalogPreparation?.close()
        observer?.close()
        tasks.close()
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun content() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
            insets
        }
        toolbar = MaterialToolbar(this@ExpressionManagerActivity).apply {
            setTitle(R.string.expression_manager_title)
            setNavigationIcon(R.drawable.ic_arrow_back)
            navigationContentDescription = getString(R.string.navigate_up)
            setNavigationOnClickListener { finish() }
            menu.add(0, 1, 0, R.string.expression_add_custom).apply {
                setIcon(R.drawable.ic_add)
                setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
            }
            menu.add(0, MENU_IMPORT, 1, R.string.expression_import)
            menu.add(0, MENU_EXPORT, 2, R.string.expression_export)
            setOnMenuItemClickListener {
                if (this@ExpressionManagerActivity.foreground && !busy) when (it.itemId) {
                    1 -> edit(null)
                    MENU_IMPORT -> if (importGeneration == null && pendingImport == null) {
                        importGeneration = repository.generation()
                        launchSystemPage(onFailure = { importGeneration = null }) {
                            importer.launch(arrayOf("application/octet-stream", "application/x-zeroinput-expressions"))
                        }
                    }
                    MENU_EXPORT -> confirmExport()
                }
                true
            }
        }
        addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))
        status = ManagementStatusView(this@ExpressionManagerActivity)
        val header = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = 1
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                status.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                return object : RecyclerView.ViewHolder(status) {}
            }
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
        }
        addView(RecyclerView(this@ExpressionManagerActivity).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = ConcatAdapter(header, this@ExpressionManagerActivity.adapter)
            itemAnimator = null
            isSaveEnabled = false
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun refresh() {
        if (!foreground || busy) return
        adapter.submit(emptyList())
        status.loading()
        val deletion = repository.generation()
        runOperation({ current -> repository.snapshot(deletion, current) }, listRead = true) { snapshot ->
            // A clear or edit can finish between the worker read and this UI delivery.
            if (deletion != repository.generation() || snapshot.revision != repository.revision()) {
                if (deletion != repository.generation()) requestedEdit = null
                refresh()
                return@runOperation
            }
            val entries = snapshot.data.custom
            adapter.submit(entries)
            status.show(if (entries.isEmpty()) getString(R.string.expression_custom_empty)
                else resources.getQuantityString(R.plurals.expression_custom_count, entries.size, entries.size))
            val id = requestedEdit?.takeIf { it.generation == deletion }?.id
            requestedEdit = null
            if (id != null) entries.firstOrNull { it.id == id }?.let(::edit)
        }
    }

    private fun drainPendingDocuments() {
        if (!foreground || busy) return
        val export = pendingExportUri
        if (export != null) {
            pendingExportUri = null
            status.clear()
            exportInFlight = true
            val deletion = exportGeneration
            runOperation({ current ->
                val library = repository
                val resolver = applicationContext.contentResolver
                check(current() && deletion == library.generation()) { "Export cancelled" }
                val bytes = library.exportEncrypted(deletion, current)
                writeNewBackup(resolver, export, bytes) { current() && deletion == library.generation() }
            }) {
                exportInFlight = false
                Toast.makeText(this, R.string.expression_exported, Toast.LENGTH_SHORT).show()
                refresh()
            }
            return
        }
        val request = pendingImport ?: return
        pendingImport = null
        if (request.generation != repository.generation()) {
            Toast.makeText(this, R.string.user_dictionary_import_expired, Toast.LENGTH_LONG).show()
            refresh()
            return
        }
        importingGeneration = request.generation
        runMutation({ current ->
            val library = repository
            val active = { current() && request.generation == library.generation() }
            check(active())
            val input = ImportDocument.selected(applicationContext.contentResolver, request.source)
            val bytes = try {
                input.readBoundedBytesAndClose(EXPRESSION_IMPORT_BYTES, active)
            } catch (_: BoundedInputTooLargeException) {
                throw ExpressionException(ExpressionFailure.TOO_LARGE)
            }
            try {
                library.importEncrypted(bytes, request.generation, current)
            } finally {
                bytes.fill(0)
            }
        }) {
            Toast.makeText(this, R.string.expression_imported, Toast.LENGTH_SHORT).show()
        }
    }

    private fun reportInterruptedTransfers() {
        reportInterruptedExport()
        if (!importUncertain) return
        importUncertain = false
        status.warnUntilReload(R.string.expression_import_uncertain, ::refresh)
        Toast.makeText(this, R.string.expression_import_uncertain, Toast.LENGTH_LONG).show()
    }

    private fun reportInterruptedExport() {
        if (!exportInterrupted) return
        exportInterrupted = false
        status.warnUntilReload(R.string.expression_export_failed, ::refresh)
        Toast.makeText(this, R.string.expression_export_failed, Toast.LENGTH_LONG).show()
    }

    private fun prepareCatalog() {
        catalogPreparation?.close()
        catalogReady = null
        form?.renderCatalog(null)
        catalogPreparation = EmojiCatalog.prepare(this) { ready ->
            catalogReady = ready || EmojiCatalog.isReady
            form?.renderCatalog(catalogReady)
        }
    }

    private fun edit(entry: PersonalExpression?) {
        if (!foreground || busy) return
        val deletion = repository.generation()
        form?.dialog?.dismiss()
        lateinit var editor: ExpressionEditorDialog
        editor = ExpressionEditorDialog(this, entry, retryCatalog = {
            if (foreground && form === editor && editor.dialog.isShowing) prepareCatalog()
        }, onDismiss = {
            if (form === editor) {
                form = null
                if (refreshAfterEdit) {
                    refreshAfterEdit = false
                    refresh()
                }
            }
        }) { draft ->
            if (form !== editor || !editor.dialog.isShowing) return@ExpressionEditorDialog
            runMutation({ current ->
                repository.save(entry, draft.value, draft.name, draft.keywords, draft.group, deletion, current)
            })
        }
        form = editor
        formGeneration = deletion
        editor.dialog.show()
        editor.renderCatalog(if (EmojiCatalog.isReady) true else catalogReady)
    }

    private fun confirmDelete(entry: PersonalExpression) {
        if (!foreground || busy) return
        val deletion = repository.generation()
        confirmation = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.expression_delete_custom)
            .setMessage(getString(R.string.expression_delete_target, entry.name, entry.value,
                getString(R.string.expression_delete_message)))
            .setOnDismissListener { if (confirmation === it) confirmation = null }
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { source, _ ->
                if (source !== confirmation || confirmation?.isShowing != true) return@setPositiveButton
                runMutation({ current -> repository.remove(entry, deletion, current) })
            }.create().also {
                it.window?.apply {
                    addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        decorView.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
                    }
                }
                it.show()
            }
    }

    private fun confirmExport() {
        if (!foreground || busy || exportRequested || pendingExportUri != null) return
        val deletion = repository.generation()
        confirmation?.dismiss()
        confirmation = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.expression_export)
            .setMessage(R.string.expression_export_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.expression_export) { source, _ ->
                if (!foreground || busy || exportRequested || source !== confirmation || confirmation?.isShowing != true) {
                    return@setPositiveButton
                }
                if (deletion != repository.generation()) {
                    reloadLibrary()
                    return@setPositiveButton
                }
                exportRequested = true
                exportGeneration = deletion
                launchSystemPage(onFailure = {
                    exportRequested = false
                    exportGeneration = null
                }) { exporter.launch("zeroinput-expressions.zexp") }
            }
            .show()
            .also { it.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    private fun runMutation(operation: (() -> Boolean) -> Unit, success: () -> Unit = {}) {
        runOperation({ current ->
            operation(current)
            // The write survived even if onPause cancels delivery to this page.
            graph.notifyExpressionsChanged(except = libraryChanged)
        }) {
            if (importingGeneration != null && importingGeneration != repository.generation()) {
                reloadLibrary()
                return@runOperation
            }
            importingGeneration = null
            reloadLibrary()
            success()
        }
    }

    private fun <T> runOperation(operation: (() -> Boolean) -> T, listRead: Boolean = false, success: (T) -> Unit) {
        if (!foreground || busy) return
        loadingList = listRead
        tasks.execute(operation) {
            success(it)
            drainPendingDocuments()
        }
    }

    private fun showFailure(error: Throwable) {
        if (importingGeneration != null && importingGeneration != repository.generation()) {
            reloadLibrary()
            return
        }
        importingGeneration = null
        val refreshRows = refreshAfterImport
        refreshAfterImport = false
        val failedExport = exportInFlight
        exportInFlight = false
        val failure = (error as? ExpressionException)?.failure
        val message = if (failedExport) R.string.expression_export_failed else when (failure) {
            ExpressionFailure.INVALID -> R.string.expression_invalid
            ExpressionFailure.TOO_LARGE -> R.string.expression_too_large
            ExpressionFailure.DUPLICATE -> R.string.expression_duplicate
            ExpressionFailure.ENTRY_CHANGED -> R.string.expression_entry_changed
            ExpressionFailure.CAPACITY -> R.string.expression_capacity
            else -> if (loadingList) R.string.management_load_failed else R.string.management_operation_failed
        }
        if (loadingList || failure == ExpressionFailure.ENTRY_CHANGED) adapter.submit(emptyList())
        if (failure == ExpressionFailure.ENTRY_CHANGED) refreshAfterEdit = false
        if (failedExport || refreshRows) status.warnUntilReload(message, ::refresh) else status.failure(message, ::refresh)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        drainPendingDocuments()
        if (refreshRows) refresh()
    }

    private fun setBusy(value: Boolean) {
        busy = value
        toolbar.menu.forEach { it.isEnabled = !value }
        form?.setBusy(value)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EDIT_ID = "expression_edit_id"
        private const val MENU_IMPORT = 2
        private const val MENU_EXPORT = 3
        private const val EXPRESSION_IMPORT_BYTES = 512 * 1024 + 64
        private const val EXPORT_INTERRUPTED = "expression_export_interrupted"
        private const val IMPORT_INTERRUPTED = "expression_import_interrupted"
        private const val IMPORT_UNCERTAIN = "expression_import_uncertain"
    }
}
