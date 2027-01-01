package dev.zeroinput.ime.textstego

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.*
import android.provider.DocumentsContract
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.auth.AuthenticationBroker
import dev.zeroinput.ime.input.isPrivateDraftDeviceAvailable
import dev.zeroinput.ime.ui.*
import dev.zeroinput.security.AuthenticationGrant
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.lang.ref.WeakReference

/** Private, input-only host. No plaintext result, credential or file URI is put in an Intent. */
class StegoSourceActivity : AppCompatActivity() {
    private val graph by lazy { (application as ZeroInputApplication).graph }
    private val main = Handler(Looper.getMainLooper())
    private var request: StegoHandoff.Request? = null
    private var receiveOnly = false
    private var workspace: StegoWorkspace? = null
    private var keyboard: ZeroInputView? = null
    private var authentication: AuthenticationBroker.RequestHandle? = null
    private var grant: AuthenticationGrant? = null
    private var authorizedSave: Boolean? = null
    private var selectedId: String? = null
    private var vaultTarget = StegoField.CARRIER
    private var vaultLocalNote = false
    private var vaultWording: StegoWordingProfile? = null
    private var fileUse: StegoWordingFile? = null
    private var selectedUri: Uri? = null
    private var resumed = false
    private var detour = false
    private val enableGuide = dev.zeroinput.ime.clipboard.ClipboardEnableGuide()
    private var enabling = false
    private var initialVaultList = false
    private var vaultWork = false
    private val active = AtomicBoolean(true)
    @Volatile private var operation = 0L
    private var generation = 0L
    @Volatile private var deadline = 0L
    private var settingsObserver: AutoCloseable? = null
    private var dialog: StegoOptionsDialog? = null
    private val fileRead = AtomicReference<StegoKeyFileRead?>()
    private val fileWrite = AtomicReference<StegoKeyFileWrite?>()
    private var timeoutMessage = R.string.stego_expired
    private val expire = Runnable {
        val write = fileWrite.getAndSet(null)
        write?.close()
        val outcome = if (write?.hasDispatched == true) R.string.stego_export_key_failed else timeoutMessage
        message(outcome)
        discard()
    }
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { discard() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setResult(RESULT_CANCELED)
        val incoming = intent
        val token = incoming.getStringExtra(EXTRA_TOKEN)
        intent = Intent()
        incoming.replaceExtras(null as Bundle?)
        request = if (savedInstanceState == null) graph.stegoHandoff.take(token) else null
        if (request == null || !isPrivateDraftDeviceAvailable(this)) { discard(); return }
        // Subsequent vault and file detours can replace the request or consume its text.
        receiveOnly = request?.kind == StegoHandoff.Kind.CARRIER
        generation = requireNotNull(request).generation
        vaultTarget = requireNotNull(request).target
        vaultWording = requireNotNull(request).wording
        fileUse = request?.fileUse
        initialVaultList = request?.kind == StegoHandoff.Kind.VAULT && request?.editor != null
        if (generation != graph.secureClipboard.captureGeneration()) { discard(); return }
        settingsObserver = graph.settings.addChangeListener { if (!enabling) main.post { discard() } }
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        resetDeadline(120_000)
        when (request?.kind) {
            StegoHandoff.Kind.CARRIER, StegoHandoff.Kind.LOCAL_NOTE -> launchWorkspace()
            StegoHandoff.Kind.FILE -> showAction(
                if (request?.cipherFile == null) R.string.stego_file_warning else R.string.cipher_file_intro,
                R.string.stego_select_file, ::pickFile)
            StegoHandoff.Kind.EXPORT_KEY_FILE -> if (StegoWordingCodec.available) {
                showAction(R.string.stego_export_key_intro, R.string.stego_export_key_location, ::pickKeyDestination)
            } else discard()
            StegoHandoff.Kind.VAULT -> showAction(R.string.stego_read_start, dev.zeroinput.ime.ui.R.string.stego_vault, ::listVault)
            StegoHandoff.Kind.SAVE -> showAction(
                if (request?.cipherSaveDeadline != null) R.string.cipher_vault_save_start else R.string.stego_save_start,
                dev.zeroinput.ime.ui.R.string.stego_save) { authenticate(save = true) }
            null -> discard()
        }
    }

    override fun onResume() {
        super.onResume(); resumed = true
        if (!deviceReady()) discard() else if (initialVaultList) {
            initialVaultList = false; listVault()
        } else showAuthorizedAction()
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) showAuthorizedAction() else if (vaultWork) discard()
    }
    override fun onPause() {
        resumed = false
        workspace?.close(); keyboard?.closeAuxiliaryInput()
        if (!detour) discard()
        super.onPause()
    }

    @SuppressLint("MissingSuperCall")
    override fun onSaveInstanceState(outState: Bundle) { outState.clear() }

    override fun onDestroy() {
        active.set(false)
        main.removeCallbacks(expire)
        workspace?.close(); keyboard?.release(); dialog?.close()
        authentication?.close(); authentication = null; grant = null
        selectedUri = null
        closeFile()
        closeRequest(); request = null
        settingsObserver?.close(); settingsObserver = null
        runCatching { unregisterReceiver(screenOff) }
        super.onDestroy()
    }

    private fun deviceReady(): Boolean = active.get() && !isFinishing &&
        SystemClock.elapsedRealtime() < deadline && isPrivateDraftDeviceAvailable(this)

    private fun current(): Boolean = deviceReady() && resumed &&
        generation == graph.secureClipboard.captureGeneration()

    private fun resetDeadline(duration: Long, message: Int? = null) {
        // A jump to authentication must never extend a decrypted result's original lifetime.
        val now = SystemClock.elapsedRealtime()
        val saveDeadline = request?.cipherSaveDeadline
        timeoutMessage = when {
            saveDeadline != null -> R.string.cipher_vault_save_expired
            message != null -> message
            request?.cipherFile != null -> R.string.cipher_file_expired
            else -> R.string.stego_expired
        }
        deadline = minOf(now + duration, saveDeadline ?: Long.MAX_VALUE)
        main.removeCallbacks(expire); main.postDelayed(expire, (deadline - now).coerceAtLeast(0L))
    }

    private fun launchWorkspace(file: ByteArray? = null) {
        workspace?.close(); keyboard?.release(); dialog?.close()
        val view = ZeroInputView(this).apply {
            applyAppearance(dev.zeroinput.ime.ui.KeyboardAppearance(workPanelDensity = graph.settings.keyboardAppearance.workPanelDensity))
        }
        keyboard = view
        val controller = StegoWorkspace({ graph }, main, view, ::current, { null }, ::message,
            onSource = { action ->
                when (action) {
                    StegoAction.KEY_FILE -> {
                        fileUse = workspace?.wordingFileUse()
                        pickFile()
                    }
                    StegoAction.VAULT, StegoAction.VAULT_COVER, StegoAction.VAULT_SECRET -> {
                        vaultLocalNote = workspace?.localNoteSelected == true
                        vaultWording = workspace?.wordingProfile
                        vaultTarget = when (action) {
                            StegoAction.VAULT_COVER -> StegoField.COVER
                            StegoAction.VAULT_SECRET -> StegoField.SECRET
                            else -> StegoField.CARRIER
                        }
                        request?.carrier?.fill('\u0000')
                        request?.carrier = if (vaultTarget == StegoField.COVER) workspace?.detachedCarrierForPaste() else null
                        workspace?.close(); listVault()
                    }
                    else -> message(R.string.stego_import_selection_failed)
                }
            }, onSave = { value ->
                request?.close(); request = StegoHandoff.Request(StegoHandoff.Kind.SAVE, value)
                resetDeadline(120_000)
                showAction(R.string.stego_save_start, dev.zeroinput.ime.ui.R.string.stego_save) { authenticate(save = true) }
            }, isKeyboard = false, onDraftActivity = { resetDeadline(120_000) })
        workspace = controller
        view.onKeyboardAction = controller::type
        view.onCandidateSelected = { index, id -> controller.command(dev.zeroinput.ime.core.InputCommand.SelectCandidate(index, id)) }
        view.onCandidatePageChanged = { controller.command(dev.zeroinput.ime.core.InputCommand.ChangeCandidatePage(it)) }
        view.onClearCompositionRequested = controller::clearComposition
        view.onHideKeyboardRequested = { discard() }
        view.onTextStegoVisibilityChanged = { if (!it && !detour && active.get()) discard() }
        view.openTextStego()
        val carrier = request?.let { if (it.target == StegoField.CARRIER) it.text else it.carrier }?.let(::String)
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            isSaveEnabled = false
            addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            protectInsets(this)
        })
        controller.open(InputLanguage.CHINESE, ChineseInputOptions(), carrier, file,
            localNote = request?.kind == StegoHandoff.Kind.LOCAL_NOTE, wording = request?.wording,
            fileUse = fileUse.takeIf { file != null }, receiveOnly = receiveOnly)
        fileUse = null
        request?.let { source -> if (source.target != StegoField.CARRIER)
            source.text?.let { controller.pasteText(source.target, String(it)) } }
        request?.text?.fill('\u0000'); request?.text = null
        request?.carrier?.fill('\u0000'); request?.carrier = null
        resetDeadline(120_000)
    }

    private fun listVault() {
        if (!current() || !graph.settings.secureClipboardEnabled || !graph.settings.stegoDefaults.vaultPaste) {
            message(R.string.stego_no_entries); return
        }
        workspace?.close()
        val expected = ++operation
        showBusy()
        val vault = graph.secureClipboard
        val owner = WeakReference(this)
        val handler = main
        enqueue {
            val entries = try { vault.summaries() } catch (_: Exception) { emptyList() }
            handler.post { owner.get()?.showVaultEntries(expected, entries) }
        }
    }

    private fun showVaultEntries(expected: Long, entries: List<dev.zeroinput.userdata.SecureClipboardSummary>) {
        if (expected != operation) return
        if (!current()) return discard()
        if (entries.isEmpty()) { message(R.string.stego_no_entries); discard(); return }
        val host = TextView(this)
        setContentView(host)
        val chooser = StegoOptionsDialog(host, ::current).apply { attachToIme = false }
        dialog = chooser
        val date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
        chooser.choose(dev.zeroinput.ime.ui.R.string.stego_vault, entries.mapIndexed { index, entry ->
            getString(R.string.stego_entry_time, index + 1, date.format(java.util.Date(entry.updatedAtEpochMillis)))
        }, onAbandoned = {
            if (dialog === chooser && expected == operation) discard()
        }) {
            dialog = null
            selectedId = entries[it].id; authenticate(save = false)
        }
    }

    private fun authenticate(save: Boolean) {
        if (!current()) return
        if (save && !graph.settings.secureClipboardEnabled) {
            enableGuide.show(window.decorView) { startAuthentication(save) }
        } else startAuthentication(save)
    }

    private fun startAuthentication(save: Boolean) {
        if (!current() || detour || grant != null) return
        val source = request ?: return
        if ((source.cipherSaveDeadline != null || source.cipherPaste != null || source.cipherFile != null) &&
            !graph.stegoHandoff.ownsSource(source)) return discard()
        resetDeadline(30_000, R.string.stego_authentication_expired)
        detour = true
        workspace?.close(); keyboard?.closeAuxiliaryInput()
        showBusy()
        authentication = AuthenticationBroker.requestCancellable(this) { result ->
            authentication = null
            detour = false
            if (!deviceReady()) { discard(); return@requestCancellable }
            if (result == null) {
                resetDeadline(120_000)
                showAction(R.string.stego_auth_retry, R.string.stego_retry_authentication) { authenticate(save) }
                return@requestCancellable
            }
            if (generation != graph.secureClipboard.captureGeneration()) { discard(); return@requestCancellable }
            grant = result
            resetDeadline(30_000, R.string.stego_confirmation_expired)
            // The callback only stages a one-use grant; a foreground click starts the read/write.
            authorizedSave = save
            showAuthorizedAction()
        }
    }

    private fun showAuthorizedAction() {
        val save = authorizedSave ?: return
        if (!current() || !hasWindowFocus()) return
        authorizedSave = null
        detour = false
        val explanation = when {
            request?.cipherSaveDeadline != null -> R.string.cipher_vault_save_confirm
            request?.cipherFile != null -> R.string.cipher_vault_file_confirm
            request?.cipherPaste != null -> R.string.cipher_vault_read_confirm
            save -> R.string.stego_save_confirm
            else -> R.string.stego_read_confirm
        }
        showAction(explanation, if (save) R.string.stego_confirm_save else R.string.stego_confirm_read) { useGrant(save) }
    }

    private fun useGrant(save: Boolean) {
        if (!current() || !hasWindowFocus() || vaultWork) return
        val source = request ?: return
        val handoff = graph.stegoHandoff
        val isCipher = source.cipherPaste != null || source.cipherFile != null || source.cipherSaveDeadline != null
        if (isCipher && !handoff.ownsSource(source)) return discard()
        if (!save && (!graph.settings.secureClipboardEnabled || !graph.settings.stegoDefaults.vaultPaste)) return discard()
        val uri = selectedUri
        if ((source.cipherFile != null) != (uri != null)) return discard()
        val authorization = grant ?: return
        grant = null
        val id = selectedId
        val addition = if (save) source.takeAddition() else null
        if (save && addition == null || !save && id == null) { discard(); return }
        selectedUri = null
        val read = if (uri != null) StegoKeyFileRead(source.cipherFile).also { fileRead.set(it) } else null
        if (save && !graph.settings.secureClipboardEnabled) {
            enabling = true
            try {
                if (!isCipher) graph.settings.secureClipboardEnabled = true
                else if (!handoff.enableForConfirmedSave(source)) {
                    addition?.close()
                    return discard()
                }
            } finally { enabling = false }
        }
        vaultWork = true
        val expected = ++operation
        showBusy()
        val vault = graph.secureClipboard
        val settings = graph.settings
        val expectedGeneration = generation
        val expectedDeadline = deadline
        val alive = active
        val context = applicationContext
        val owner = WeakReference(this)
        val handler = main
        if (!enqueue {
            var value: CharArray? = null
            var factor: ByteArray? = null
            val valid = { alive.get() && SystemClock.elapsedRealtime() < expectedDeadline &&
                expectedGeneration == vault.captureGeneration() && settings.secureClipboardEnabled &&
                (!isCipher || handoff.ownsSource(source)) &&
                (save || settings.stegoDefaults.vaultPaste) && isPrivateDraftDeviceAvailable(context) }
            val success = try {
                if (!valid()) false
                else if (save) {
                    requireNotNull(addition).consume { vault.add("", it, authorization, expectedGeneration, valid) }; true
                } else {
                    // A selected URI is opened only after explicit confirmation. Neither input crosses authentication.
                    if (read != null) factor = read.read(context.contentResolver, requireNotNull(uri), valid)
                    if ((read == null || factor != null) && valid()) {
                        value = vault.read(requireNotNull(id), authorization, expectedGeneration, valid)?.toCharArray()
                    }
                    value != null
                }
            } catch (_: Exception) { false }
            finally { addition?.close() }
            val delivered = value
            val paired = factor
            if (!valid() || !handler.post {
                val activity = owner.get()
                if (activity == null) {
                    paired?.fill(0)
                    delivered?.fill('\u0000')
                } else activity.completeGrant(expected, success, save, delivered, paired)
            }) {
                paired?.fill(0)
                delivered?.fill('\u0000')
            }
        }) addition?.close()
    }

    private fun completeGrant(expected: Long, success: Boolean, save: Boolean, value: CharArray?, factor: ByteArray?) {
        if (!current() || !hasWindowFocus() || expected != operation) {
            factor?.fill(0); value?.fill('\u0000'); return
        }
        vaultWork = false
        val source = request
        if (source != null && (source.cipherPaste != null || source.cipherFile != null)) {
            val accepted = try {
                if (success && value != null) graph.stegoHandoff.offerCipherPaste(source, value, factor)
                else { value?.fill('\u0000'); false }
            } finally { factor?.fill(0) }
            message(if (accepted) R.string.cipher_vault_return else R.string.stego_paste_failed)
            discard()
            return
        }
        factor?.fill(0)
        if (success && !save && value != null) {
            if (!graph.settings.secureClipboardEnabled || !graph.settings.stegoDefaults.vaultPaste ||
                !StegoPastePolicy.accepts(vaultTarget, java.nio.CharBuffer.wrap(value))) {
                value.fill('\u0000'); message(R.string.stego_paste_failed); discard(); return
            }
            val editor = request?.takeIf { it.kind == StegoHandoff.Kind.VAULT }?.editor
            if (editor != null) {
                val accepted = graph.stegoHandoff.offerPaste(value, editor, vaultTarget, generation, request?.carrier?.copyOf(),
                    wording = vaultWording)
                message(if (accepted) R.string.stego_paste_return else R.string.stego_paste_failed); discard(); return
            }
            val carrier = request?.carrier?.copyOf()
            val kind = if (vaultLocalNote) StegoHandoff.Kind.LOCAL_NOTE else StegoHandoff.Kind.CARRIER
            request?.close(); request = StegoHandoff.Request(kind, value, target = vaultTarget, carrier = carrier,
                wording = vaultWording)
            launchWorkspace()
        } else { value?.fill('\u0000'); message(if (success) R.string.clipboard_import_saved else R.string.stego_failed); discard() }
    }

    @Suppress("DEPRECATION")
    private fun pickFile() {
        if (!current() || detour) return
        val source = request ?: return
        if (source.cipherFile != null && (!hasWindowFocus() || !graph.stegoHandoff.readingFile(source))) return discard()
        detour = true
        workspace?.close(); keyboard?.closeAuxiliaryInput()
        resetDeadline(120_000)
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .apply { if (source.cipherFile != null) putExtra(Intent.EXTRA_LOCAL_ONLY, true) }
                .addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), FILE_REQUEST)
        } catch (_: RuntimeException) { discard() }
    }

    @Suppress("DEPRECATION")
    private fun pickKeyDestination() {
        if (!current() || request?.kind != StegoHandoff.Kind.EXPORT_KEY_FILE) return
        detour = true
        resetDeadline(120_000)
        try {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT)
                .setType("application/octet-stream").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true).putExtra(Intent.EXTRA_TITLE, "zeroinput.zikey")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION), EXPORT_REQUEST)
        } catch (_: RuntimeException) { discard() }
    }

    @Deprecated("Uses the bounded legacy Activity result contract")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val exporting = request?.kind == StegoHandoff.Kind.EXPORT_KEY_FILE
        val expectedCode = if (exporting) EXPORT_REQUEST else FILE_REQUEST
        if (!detour || resultCode != RESULT_OK || !deviceReady() || requestCode != expectedCode) {
            discard(); return
        }
        detour = false
        val uri = data?.data
        if (uri?.scheme != "content" || data.clipData?.itemCount?.let { it != 1 } == true) { discard(); return }
        if (request?.cipherFile != null && (uri.authority.isNullOrBlank() ||
                data.clipData?.getItemAt(0)?.let { it.uri != uri || it.intent != null || it.text != null } == true)) {
            discard(); return
        }
        if (exporting && !DocumentsContract.isDocumentUri(this, uri)) { discard(); return }
        selectedUri = uri
        resetDeadline(30_000)
        if (exporting) showAction(R.string.stego_export_key_confirm, R.string.stego_export_key_write, ::writeKeyFile)
        else showFileConfirmation()
    }

    private fun showFileConfirmation() {
        val use = request?.cipherFile
        if (use == null || !graph.settings.secureClipboardEnabled || !graph.settings.stegoDefaults.vaultPaste) {
            return showAction(R.string.stego_confirm_file, android.R.string.ok, ::readFile)
        }
        showActions(R.string.cipher_vault_file_choice, android.R.string.ok, ::readFile) {
            val owner = request ?: return@showActions
            if (!current() || !hasWindowFocus() || selectedUri == null || !graph.stegoHandoff.readingFile(owner)) {
                discard()
                return@showActions
            }
            vaultTarget = use.pasteUse().target
            listVault()
        }
    }

    private fun readFile() {
        if (!current() || !hasWindowFocus()) return
        val uri = selectedUri ?: return
        val source = request?.takeIf { it.kind == StegoHandoff.Kind.FILE && it.editor != null }
        val handoff = graph.stegoHandoff
        if (source != null && !handoff.readingFile(source)) return discard()
        selectedUri = null
        val expected = ++operation
        resetDeadline(120_000, R.string.stego_file_timeout)
        val importDeadline = deadline
        showBusy()
        val alive = active
        val context = applicationContext
        val resolver = context.contentResolver
        val read = StegoKeyFileRead(source?.cipherFile)
        fileRead.getAndSet(read)?.close()
        val owner = WeakReference(this)
        val handler = main
        enqueue {
            val valid = { alive.get() && SystemClock.elapsedRealtime() < importDeadline &&
                (source == null || handoff.readingFile(source)) && isPrivateDraftDeviceAvailable(context) }
            val factor = read.read(resolver, uri, valid)
            if (!valid() || !handler.post {
                val activity = owner.get()
                if (activity == null) factor?.fill(0) else activity.completeFile(expected, factor)
            }) factor?.fill(0)
        }
    }

    private fun completeFile(expected: Long, factor: ByteArray?) {
        if (expected != operation) { factor?.fill(0); return }
        val source = request
        val failure = if (source?.cipherFile == null) R.string.stego_failed else R.string.cipher_file_failed
        if (!current() || !hasWindowFocus() || factor == null || source == null) {
            factor?.fill(0); message(failure); discard(); return
        }
        try {
            if (source.kind == StegoHandoff.Kind.FILE && source.editor != null) {
                message(when {
                    !graph.stegoHandoff.offerFile(source, factor) -> failure
                    source.cipherFile != null -> R.string.cipher_file_imported
                    else -> R.string.stego_file_imported
                })
                discard()
            } else { launchWorkspace(factor); message(R.string.stego_file_imported) }
        } finally { factor.fill(0) }
    }

    private fun writeKeyFile() {
        if (!current() || !hasWindowFocus() || request?.kind != StegoHandoff.Kind.EXPORT_KEY_FILE) return
        val uri = selectedUri ?: return
        selectedUri = null
        val expected = ++operation
        resetDeadline(30_000, R.string.stego_export_key_not_written)
        val writeDeadline = deadline
        showBusy()
        val context = applicationContext
        val owner = WeakReference(this)
        val handler = main
        val alive = active
        val vault = graph.secureClipboard
        val expectedGeneration = generation
        val write = StegoKeyFileWrite()
        fileWrite.getAndSet(write)?.close()
        enqueue {
            val outcome = write.write(context.contentResolver, uri) {
                alive.get() && SystemClock.elapsedRealtime() < writeDeadline &&
                    expectedGeneration == vault.captureGeneration() && isPrivateDraftDeviceAvailable(context)
            }
            handler.post { owner.get()?.completeKeyFileExport(expected, outcome) }
        }
    }

    private fun completeKeyFileExport(expected: Long, outcome: StegoKeyFileWriteResult) {
        if (expected != operation) return
        if (!current() || !hasWindowFocus()) return discard()
        fileWrite.set(null)
        message(when (outcome) {
            StegoKeyFileWriteResult.WRITTEN -> R.string.stego_export_key_done
            StegoKeyFileWriteResult.NOT_WRITTEN -> R.string.stego_export_key_not_written
            StegoKeyFileWriteResult.UNCERTAIN -> R.string.stego_export_key_failed
        })
        discard()
    }

    private fun closeFile() {
        fileRead.getAndSet(null)?.close()
        fileWrite.getAndSet(null)?.let { graph.stegoHandoff.abandonKeyExport(it) }
    }

    private fun closeRequest() {
        request?.let {
            graph.stegoHandoff.cancelSource(it)
            it.close()
        }
    }

    private fun showBusy() { showAction(R.string.stego_busy, null) {} }
    private fun showAction(message: Int, action: Int?, click: () -> Unit) = showActions(message, action, click, null)
    private fun showActions(message: Int, action: Int?, click: () -> Unit, withVault: (() -> Unit)?) {
        dialog?.close()
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            addView(TextView(context).apply { setText(message); textSize = 17f; setPadding(24, 24, 24, 24) })
            fun button(label: Int, onClick: () -> Unit) = addView(MaterialButton(context).apply {
                setText(label); minHeight = (48 * resources.displayMetrics.density).toInt()
                filterTouchesWhenObscured = true
                setOnClickListener { if (isAttachedToWindow && current()) onClick() }
            })
            if (action != null) button(action, click)
            if (withVault != null) button(R.string.cipher_vault_with_file, withVault)
        }
        val root = ScrollView(this).apply {
            isFillViewport = true
            isSaveEnabled = false
            addView(controls)
        }
        protectInsets(root)
        setContentView(root)
    }

    private fun protectInsets(view: View) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { owner, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            owner.setPadding(bars.left, bars.top, bars.right, bars.bottom); insets
        }
    }

    private fun enqueue(action: () -> Unit): Boolean = try {
        StegoSourceWorker.executor.execute(action); true
    } catch (_: RejectedExecutionException) { message(R.string.stego_worker_busy); discard(); false }
    private fun message(id: Int) { Toast.makeText(this, id, Toast.LENGTH_LONG).show() }
    private fun discard() {
        main.removeCallbacks(expire)
        enableGuide.close()
        active.set(false); operation++; grant = null; authorizedSave = null; selectedUri = null
        workspace?.close(); dialog?.close(); closeRequest(); closeFile()
        finish()
    }

    companion object {
        const val EXTRA_TOKEN = "dev.zeroinput.ime.textstego.TOKEN"
        private const val FILE_REQUEST = 1
        private const val EXPORT_REQUEST = 2
    }
}
