package dev.zeroinput.ime.clipboard

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ai.AiContentInbox
import dev.zeroinput.ime.ai.AiImportedContent
import dev.zeroinput.ime.auth.AuthenticationBroker
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.security.AuthenticationGrant
import dev.zeroinput.userdata.ClipboardFullException
import java.lang.ref.WeakReference
import java.util.concurrent.RejectedExecutionException

/** Untrusted input only: this component never lists vault contents or returns data. */
class ClipboardImportActivity : AppCompatActivity() {
    private val graph by lazy { (application as ZeroInputApplication).graph }
    private val worker = BoundedExecutors.singleThread("zeroinput-text-import", 1)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var request: ClipboardImportRequest? = null
    private var screen: ClipboardImportView? = null
    private var authentication: AuthenticationBroker.RequestHandle? = null
    private var grant: AuthenticationGrant? = null
    private var settingsListener: AutoCloseable? = null
    private val enableGuide = ClipboardEnableGuide()
    private var enabling = false
    private var resumed = false
    private var previewShown = false
    private var saving = false
    private var vaultGeneration = 0L
    private val expire = Runnable { discardAndFinish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setResult(RESULT_CANCELED)
        val incoming = intent
        intent = Intent()
        receiveIncoming(incoming, savedInstanceState == null)
    }

    private fun receiveIncoming(incoming: Intent, accept: Boolean = true) {
        request = if (accept) ClipboardImportIntent.parse(incoming) else null
        incoming.replaceExtras(null as Bundle?)
        incoming.clipData = null
        if (request == null) {
            showMessage(R.string.clipboard_import_invalid)
            finish()
            return
        }
        vaultGeneration = graph.secureClipboard.captureGeneration()
        screen = ClipboardImportView(this).also {
            it.onCancel = ::discardAndFinish
            it.onAction = ::performAction
            it.onAiAction = ::importAiContext
            it.onStegoAction = ::importStegoText
            it.showReview(requireNotNull(request).length, graph.settings.secureClipboardEnabled,
                allowsAiImport = requireNotNull(request).allowsAiImport &&
                    graph.settings.learningEnabled && !graph.settings.incognitoMode,
                allowsStegoImport = requireNotNull(request).allowsStegoImport)
            setContentView(it)
        }
        settingsListener = graph.settings.addChangeListener {
            if (!enabling) discardAndFinish()
        }
        mainHandler.postDelayed(expire, DRAFT_TIMEOUT_MILLIS)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        showPreviewIfFocused()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) showPreviewIfFocused()
        else if (previewShown || saving) discardAndFinish()
    }

    private fun showPreviewIfFocused() {
        if (previewShown || !resumed || !hasWindowFocus() || isFinishing ||
            request?.phase != ClipboardImportRequest.Phase.AUTHORIZED) return
        val text = request?.copyText() ?: return discardAndFinish()
        previewShown = true
        screen?.showAuthorized(text)
    }

    override fun onPause() {
        resumed = false
        if (request?.phase != ClipboardImportRequest.Phase.AUTHENTICATING) discardAndFinish()
        super.onPause()
    }

    override fun onStop() {
        screen?.clearText()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        discardAndFinish()
    }

    @SuppressLint("MissingSuperCall") // This private page deliberately persists no state.
    override fun onSaveInstanceState(outState: Bundle) {
        // Drafts, grant-dependent views and framework state are all discarded on recreation.
        outState.clear()
    }

    override fun onDestroy() {
        discard()
        super.onDestroy()
    }

    private fun performAction() {
        if (!resumed || !hasWindowFocus() || isFinishing) return
        val current = request ?: return
        when (current.phase) {
            ClipboardImportRequest.Phase.REVIEW -> {
                if (graph.settings.secureClipboardEnabled) authenticate(current)
                else screen?.let { view -> enableGuide.show(view) {
                    if (resumed && !isFinishing && request === current) authenticate(current)
                } }
            }
            ClipboardImportRequest.Phase.AUTHORIZED -> save(current)
            else -> Unit
        }
    }

    private fun importAiContext() {
        if (!resumed || !hasWindowFocus() || isFinishing ||
            !graph.settings.learningEnabled || graph.settings.incognitoMode) return
        val current = request ?: return
        val text = current.copyForAi() ?: return
        when (graph.aiContentInbox.put(AiImportedContent(text.toCharArray(), emptyList()))) {
            AiContentInbox.PutResult.INVALID_TEXT -> showMessage(R.string.ai_import_invalid_text)
            AiContentInbox.PutResult.UNAVAILABLE -> showMessage(R.string.operation_failed)
            AiContentInbox.PutResult.READY -> {
                Toast.makeText(this, R.string.ai_import_ready, Toast.LENGTH_LONG).show()
                discardAndFinish()
            }
        }
    }

    private fun importStegoText() {
        if (!resumed || !hasWindowFocus() || isFinishing || !dev.zeroinput.ime.input.isPrivateDraftDeviceAvailable(this)) return
        val chars = request?.takeForStego() ?: return
        val token = graph.stegoHandoff.put(dev.zeroinput.ime.textstego.StegoHandoff.Request(
            dev.zeroinput.ime.textstego.StegoHandoff.Kind.CARRIER, chars))
        try {
            startActivity(Intent(this, dev.zeroinput.ime.textstego.StegoSourceActivity::class.java)
                .putExtra(dev.zeroinput.ime.textstego.StegoSourceActivity.EXTRA_TOKEN, token))
        } catch (_: RuntimeException) {
            graph.stegoHandoff.discard(token)
            showMessage(R.string.stego_failed)
        }
        discardAndFinish()
    }

    private fun authenticate(current: ClipboardImportRequest) {
        if (!current.beginAuthentication()) return
        screen?.showBusy(authenticating = true)
        val enable = !graph.settings.secureClipboardEnabled
        authentication = AuthenticationBroker.requestCancellable(this) { result ->
            authentication = null
            if (request !== current || isFinishing || isDestroyed) return@requestCancellable
            if (result == null) {
                showMessage(R.string.authentication_failed)
                discardAndFinish()
                return@requestCancellable
            }
            if (!current.authorize(result.deadlineMillis)) {
                discardAndFinish()
                return@requestCancellable
            }
            if (enable) {
                enabling = true
                graph.settings.secureClipboardEnabled = true
                enabling = false
            }
            grant = result
            mainHandler.removeCallbacks(expire)
            mainHandler.postDelayed(expire, (result.deadlineMillis - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            showPreviewIfFocused()
        }
    }

    private fun save(current: ClipboardImportRequest) {
        val authorization = grant ?: return
        if (!graph.settings.secureClipboardEnabled || !current.beginSave()) return
        saving = true
        grant = null
        val label = screen?.label().orEmpty()
        screen?.showBusy(authenticating = false)
        val vault = graph.secureClipboard
        val generation = vaultGeneration
        val owner = WeakReference(this)
        val handler = mainHandler
        try {
            worker.execute {
                val message = try {
                    val text = current.copyChars()
                    if (text == null) R.string.operation_failed else try {
                        vault.add(label, text, authorization, generation, current::isSaving)
                        R.string.clipboard_import_saved
                    } finally {
                        text.fill('\u0000')
                    }
                } catch (_: ClipboardFullException) {
                    R.string.import_full
                } catch (_: Exception) {
                    R.string.import_save_unknown
                } finally {
                    current.close()
                }
                handler.post { owner.get()?.completeSave(current, message) }
            }
        } catch (_: RejectedExecutionException) {
            completeSave(current, R.string.operation_failed)
        }
    }

    private fun completeSave(current: ClipboardImportRequest, message: Int) {
        if (request !== current || isFinishing || isDestroyed) return
        saving = false
        showMessage(message)
        discardAndFinish()
    }

    private fun discardAndFinish() {
        discard()
        finish()
    }

    private fun discard() {
        enableGuide.close()
        request?.close()
        request = null
        if (saving) {
            saving = false
            showMessage(R.string.import_save_unknown)
        }
        grant = null
        screen?.clearText()
        screen?.onAction = {}
        screen?.onAiAction = {}
        screen?.onStegoAction = {}
        screen?.onCancel = {}
        authentication?.close()
        authentication = null
        settingsListener?.close()
        settingsListener = null
        mainHandler.removeCallbacks(expire)
        worker.shutdownNow()
    }

    private fun showMessage(message: Int) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val DRAFT_TIMEOUT_MILLIS = 120_000L
    }
}
