package dev.zeroinput.ime.settings

import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.auth.AuthenticationBroker
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.ime.clipboard.PendingClipboardAddition
import dev.zeroinput.security.AuthenticationGrant
import dev.zeroinput.userdata.ClipboardFullException
import dev.zeroinput.userdata.SecureClipboardMetadata
import dev.zeroinput.userdata.SecureClipboardVault
import java.util.concurrent.RejectedExecutionException

class SecureClipboardManagerActivity : AppCompatActivity() {
    private val graph by lazy { (application as ZeroInputApplication).graph }
    private val worker = BoundedExecutors.singleThread(
        name = "zeroinput-secure-clipboard-settings",
        queueCapacity = 8,
    )
    private lateinit var screen: SecureClipboardManagerView
    private var metadata: List<SecureClipboardMetadata> = emptyList()
    private var listGeneration: Long? = null
    private var deletionObserver: AutoCloseable? = null
    private var settingsObserver: AutoCloseable? = null
    private val enableGuide = dev.zeroinput.ime.clipboard.ClipboardEnableGuide()
    private var initialOpenPending = true
    private var authenticationInProgress = false
    private var busy = false
    private var authenticationGeneration = 0L
    private var authenticationRequest: AuthenticationBroker.RequestHandle? = null
    private var privateDialog: androidx.appcompat.app.AlertDialog? = null
    private var pendingAddition: PendingClipboardAddition? = null
    private val draftHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val expireAddition = Runnable {
        pendingAddition?.close()
        pendingAddition = null
        if (authenticationInProgress) {
            authenticationGeneration++
            authenticationRequest?.close()
            authenticationRequest = null
            authenticationInProgress = false
            setBusy(false)
            screen.clearMetadata()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        screen = SecureClipboardManagerView(this)
        ViewCompat.setOnApplyWindowInsetsListener(screen) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(screen)
        bindScreen()
        deletionObserver = graph.secureClipboard.observeDeletion {
            draftHandler.post { checkList() }
        }
        settingsObserver = graph.settings.observeSecureClipboardEnabled {
            if (!isFinishing && !isDestroyed) {
                // Each transition retires the request, even before the first list exists.
                // Our own authenticated enable runs after the request has been consumed.
                if (authenticationInProgress || listGeneration != null) revokeList()
                else if (!initialOpenPending && !busy) renderLocked()
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && initialOpenPending && !isFinishing) {
            initialOpenPending = false
            openVault()
        }
    }

    override fun onPause() {
        enableGuide.close()
        super.onPause()
    }

    override fun onStop() {
        privateDialog?.dismiss()
        screen.clearMetadata()
        if (!authenticationInProgress) {
            metadata = emptyList()
            if (!isChangingConfigurations) finish()
        }
        super.onStop()
    }

    override fun onDestroy() {
        deletionObserver?.close()
        settingsObserver?.close()
        listGeneration = null
        draftHandler.removeCallbacks(expireAddition)
        privateDialog?.dismiss()
        authenticationGeneration++
        authenticationRequest?.close()
        authenticationRequest = null
        pendingAddition?.close()
        pendingAddition = null
        metadata = emptyList()
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.clear()
    }

    private fun bindScreen() {
        screen.onAssembleRequested = ::chooseFragments
        screen.onBackRequested = ::finish
        screen.onAddRequested = ::showAddDialog
        screen.onEnableRequested = { enableGuide.show(screen, onContinue = ::enableAndOpen) }
        screen.onDeleteRequested = ::confirmDelete
        screen.onReloadRequested = ::openVault
    }

    private fun checkList(): Long? {
        val expected = listGeneration ?: return null
        if (isFinishing || isDestroyed) return null
        if (graph.settings.secureClipboardEnabled && expected == graph.secureClipboard.captureGeneration()) return expected
        revokeList()
        return null
    }

    private fun revokeList() {
        listGeneration = null
        authenticationGeneration++
        authenticationRequest?.close()
        authenticationRequest = null
        authenticationInProgress = false
        pendingAddition?.let(::releaseAddition)
        privateDialog?.dismiss()
        privateDialog = null
        metadata = emptyList()
        setBusy(false)
        renderLocked()
    }

    private fun renderLocked() {
        if (graph.settings.secureClipboardEnabled) screen.renderFailure(R.string.secure_clipboard_locked)
        else screen.renderDisabled()
    }

    private fun chooseFragments() {
        if (busy || metadata.isEmpty() || !hasWindowFocus()) return
        val generation = checkList() ?: return
        val entries = metadata
        val chosen = LinkedHashSet<String>()
        val time = java.text.DateFormat.getDateTimeInstance()
        val names = entries.mapIndexed { index, item ->
            val ordinal = getString(R.string.secure_clipboard_ordinal, index + 1)
            listOf(ordinal, item.label, time.format(java.util.Date(item.updatedAtEpochMillis)))
                .filter(String::isNotBlank).joinToString(" · ")
        }.toTypedArray()
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.assembly_select)
            .setMultiChoiceItems(names, null) { owner, index, checked ->
                val id = entries[index].id
                if (!checked) chosen.remove(id)
                else if (chosen.size < 8) chosen.add(id)
                else {
                    (owner as androidx.appcompat.app.AlertDialog).listView.setItemChecked(index, false)
                    Toast.makeText(this, R.string.assembly_limit, Toast.LENGTH_SHORT).show()
                }
                (owner as androidx.appcompat.app.AlertDialog).getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = chosen.isNotEmpty()
            }
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.assembly_title) { _, _ ->
                if (chosen.isNotEmpty() && checkList() == generation) {
                    startActivity(dev.zeroinput.ime.clipboard.ClipboardAssemblyActivity.intent(this, chosen.toList(), generation))
                }
            }.create()
        protectDialog(dialog)
        dialog.setOnDismissListener { if (privateDialog === dialog) privateDialog = null }
        dialog.show()
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).apply {
            isEnabled = false
            filterTouchesWhenObscured = true
        }
    }

    private fun openVault() {
        if (!graph.settings.secureClipboardEnabled) {
            screen.renderDisabled()
            return
        }
        screen.renderLoading()
        authenticate(onGranted = ::loadMetadata)
    }

    private fun enableAndOpen() {
        authenticate { grant, expected ->
            graph.settings.secureClipboardEnabled = true
            loadMetadata(grant, expected)
        }
    }

    private fun loadMetadata(grant: AuthenticationGrant, generation: Long) {
        listGeneration = generation
        runVaultOperation(
            operation = { graph.secureClipboard.metadata(grant, generation) },
            listRead = true,
            onSuccess = {
                metadata = it
                screen.renderEntries(it)
            },
        )
    }

    private fun showAddDialog() {
        if (busy) return
        val generation = checkList() ?: return
        val label = secureField(R.string.secure_item_label, SecureClipboardVault.MAX_LABEL_LENGTH,
            multiline = false, concealed = false)
        val value = secureField(R.string.secure_item_value, SecureClipboardVault.MAX_VALUE_LENGTH,
            multiline = true, concealed = true)
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isSaveEnabled = false
            setPadding(dp(20), dp(8), dp(20), 0)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            }
            addView(label)
            addView(value)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.add_secure_item)
            .setView(form)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .create()
        protectDialog(dialog)
        dialog.setOnDismissListener {
            label.editText?.text?.clear()
            value.editText?.text?.clear()
            if (privateDialog === dialog) privateDialog = null
        }
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).apply {
                filterTouchesWhenObscured = true
                setOnClickListener {
                    if (checkList() != generation) return@setOnClickListener
                    val editable = value.editText?.text
                    val secret = CharArray(editable?.length ?: 0)
                    editable?.getChars(0, editable.length, secret, 0)
                    if (secret.isEmpty() || secret.all(Char::isWhitespace)) {
                        secret.fill('\u0000')
                        value.error = context.getString(R.string.secure_item_required)
                        return@setOnClickListener
                    }
                    val itemLabel = label.editText?.text?.toString().orEmpty()
                    val draft = PendingClipboardAddition(secret)
                    pendingAddition?.close()
                    pendingAddition = draft
                    draftHandler.removeCallbacks(expireAddition)
                    draftHandler.postDelayed(expireAddition, PendingClipboardAddition.TIMEOUT_MILLIS)
                    dialog.dismiss()
                    authenticate(onCancelled = { releaseAddition(draft) }) { grant, _ ->
                        addItem(itemLabel, draft, grant, generation)
                    }
                }
            }
        }
        dialog.show()
    }

    private fun secureField(
        hint: Int,
        maxLength: Int,
        multiline: Boolean,
        concealed: Boolean,
    ): TextInputLayout {
        val field = TextInputEditText(this).apply {
            isSaveEnabled = false
            val variation = if (concealed) {
                InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            }
            inputType = InputType.TYPE_CLASS_TEXT or variation or
                if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            if (!multiline) imeOptions = imeOptions or EditorInfo.IME_ACTION_NEXT
            maxLines = if (multiline) 6 else 1
            filterTouchesWhenObscured = true
        }
        return TextInputLayout(this).apply {
            setHint(hint)
            if (concealed) endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            addView(field)
            field.filters = arrayOf(InputFilter { _, start, end, destination, from, to ->
                if (end - start <= maxLength - (destination.length - (to - from))) {
                    error = null
                    null
                } else {
                    error = context.getString(R.string.secure_clipboard_edit_too_long, maxLength)
                    // Reject a replacement without deleting its selected range.
                    destination.subSequence(from, to)
                }
            })
        }
    }

    private fun addItem(label: String, draft: PendingClipboardAddition, grant: AuthenticationGrant, generation: Long) {
        val vault = graph.secureClipboard
        runVaultOperation(
            operation = {
                try {
                    draft.consume { chars ->
                        vault.add(label, chars, grant, generation) { draft.isActive() && graph.settings.secureClipboardEnabled }
                    }
                }
                finally { draftHandler.post { releaseAddition(draft) } }
            },
            onRejected = { releaseAddition(draft) },
            onSuccess = { added ->
                metadata = (metadata + added).sortedWith(SecureClipboardMetadata.DISPLAY_ORDER)
                screen.renderEntries(metadata)
            },
        )
    }

    private fun releaseAddition(draft: PendingClipboardAddition) {
        draft.close()
        if (pendingAddition === draft) {
            pendingAddition = null
            draftHandler.removeCallbacks(expireAddition)
        }
    }

    private fun confirmDelete(item: SecureClipboardMetadata) {
        val position = metadata.indexOf(item)
        if (busy || position < 0) return
        val generation = checkList() ?: return
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_secure_item)
            .setMessage(listOf(item.rowTitle(this, position), item.rowDetails(this)).joinToString("\n"))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                if (checkList() == generation) authenticate { grant, _ -> deleteItem(item, grant, generation) }
            }
            .create()
        protectDialog(dialog)
        dialog.setOnDismissListener { if (privateDialog === dialog) privateDialog = null }
        dialog.show()
    }

    private fun protectDialog(dialog: androidx.appcompat.app.AlertDialog) {
        privateDialog = dialog
        dialog.window?.apply {
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            decorView.isSaveEnabled = false
            decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                decorView.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            }
        }
    }

    private fun deleteItem(item: SecureClipboardMetadata, grant: AuthenticationGrant, generation: Long) {
        // An accepted removal advances the vault generation before I/O can finish.
        // Retire the list now, but still report a storage failure to this request's owner.
        revokeList()
        setBusy(true)
        val ticket = authenticationGeneration
        fun completed(success: Boolean) {
            if (isFinishing || isDestroyed || ticket != authenticationGeneration) return
            setBusy(false)
            if (!graph.settings.secureClipboardEnabled) screen.renderDisabled()
            else if (!success) showOperationFailure(listRead = false)
        }
        val vault = graph.secureClipboard
        val settings = graph.settings
        try {
            worker.execute {
                val removed = runCatching {
                    settings.secureClipboardEnabled && vault.remove(item.id, grant, generation)
                }.getOrDefault(false)
                runOnUiThread { completed(removed) }
            }
        } catch (_: RejectedExecutionException) {
            completed(false)
        }
    }

    private fun authenticate(
        onCancelled: () -> Unit = {},
        onGranted: (AuthenticationGrant, Long) -> Unit,
    ) {
        if (busy) { onCancelled(); return }
        setBusy(true)
        authenticationInProgress = true
        val generation = ++authenticationGeneration
        val expected = listGeneration ?: graph.secureClipboard.captureGeneration()
        val wasEnabled = graph.settings.secureClipboardEnabled
        authenticationRequest?.close()
        authenticationRequest = AuthenticationBroker.requestCancellable(this) authCallback@{ grant ->
            if (generation != authenticationGeneration) { onCancelled(); return@authCallback }
            authenticationRequest = null
            authenticationInProgress = false
            if (isFinishing || isDestroyed) { onCancelled(); return@authCallback }
            if (expected != graph.secureClipboard.captureGeneration() || wasEnabled != graph.settings.secureClipboardEnabled) {
                onCancelled()
                revokeList()
            } else if (grant != null) {
                onGranted(grant, expected)
            } else {
                onCancelled()
                // Additional authentication does not extend the previous list
                // authorization after cancellation or timeout.
                metadata = emptyList()
                screen.clearMetadata()
                setBusy(false)
                finish()
            }
        }
    }

    private fun <T> runVaultOperation(operation: () -> T, onRejected: () -> Unit = {}, listRead: Boolean = false, onSuccess: (T) -> Unit) {
        val expected = checkList() ?: run { onRejected(); return }
        val ticket = authenticationGeneration
        try {
            worker.execute {
                val result = runCatching(operation)
                runOnUiThread {
                    if (isFinishing || isDestroyed || ticket != authenticationGeneration || checkList() != expected) return@runOnUiThread
                    setBusy(false)
                    result.onSuccess(onSuccess).onFailure { showOperationFailure(listRead, it) }
                }
            }
        } catch (_: RejectedExecutionException) {
            onRejected()
            setBusy(false)
            showOperationFailure(listRead)
        }
    }

    private fun setBusy(value: Boolean) {
        busy = value
        screen.setActionsEnabled(!value)
    }

    private fun showOperationFailure(listRead: Boolean, failure: Throwable? = null) {
        listGeneration = null
        metadata = emptyList()
        val message = when {
            failure is ClipboardFullException -> R.string.secure_clipboard_full_manage
            listRead -> R.string.secure_clipboard_load_failed
            else -> R.string.secure_clipboard_operation_failed
        }
        screen.renderFailure(message)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
