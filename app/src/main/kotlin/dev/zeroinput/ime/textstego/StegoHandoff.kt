package dev.zeroinput.ime.textstego

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import dev.zeroinput.ime.settings.SettingsRepository
import dev.zeroinput.ime.clipboard.PasteEditorIdentity
import dev.zeroinput.ime.clipboard.PendingClipboardAddition
import dev.zeroinput.ime.ui.StegoField
import dev.zeroinput.ime.ui.ToolbarAction
import java.util.UUID

/** One-use internal transfer. Only an opaque ID crosses an Intent. No editor/Activity/callback. */
internal class StegoHandoff(private val context: Context, private val settings: SettingsRepository,
                            private val generation: () -> Long) : AutoCloseable {
    enum class Kind { CARRIER, VAULT, FILE, EXPORT_KEY_FILE, SAVE, LOCAL_NOTE }
    class Request(val kind: Kind, var text: CharArray? = null, val editor: PasteEditorIdentity? = null,
                  val target: StegoField = StegoField.CARRIER, var carrier: CharArray? = null,
                  val wording: StegoWordingProfile? = null, val fileUse: StegoWordingFile? = null,
                  val cipherFile: CipherFileUse? = null, val cipherPaste: CipherPasteUse? = null,
                  val cipherSaveDeadline: Long? = null, val pairedFile: FileReturn? = null) : AutoCloseable {
        var generation = -1L
            internal set
        fun validPurpose(): Boolean {
            // Returned files and vault entries can only be consumed in the IME.
            if (pairedFile != null) return false
            if (cipherPaste != null) return kind == Kind.VAULT && editor != null && target == cipherPaste.target &&
                !cipherPaste.mode.file && cipherPaste.format.supports(cipherPaste.mode) &&
                text == null && carrier == null && wording == null &&
                fileUse == null && cipherFile == null && cipherSaveDeadline == null
            if (cipherSaveDeadline != null) return kind == Kind.SAVE && editor == null && target == StegoField.CARRIER &&
                carrier == null && wording == null && fileUse == null && cipherFile == null &&
                cipherSaveDeadline - SystemClock.elapsedRealtime() in 1L..30_000L &&
                text?.let { StegoPastePolicy.accepts(StegoField.SECRET, java.nio.CharBuffer.wrap(it)) } == true
            if (kind != Kind.FILE) return cipherFile == null
            if (text != null || carrier != null) return false
            return cipherFile == null || (cipherFile.supported && editor != null && target == StegoField.CARRIER &&
                wording == null && fileUse == null)
        }
        /** The worker also checks the original result deadline throughout the write. */
        @Synchronized fun takeAddition(): PendingClipboardAddition? {
            if (kind != Kind.SAVE) return null
            if (!validPurpose()) { close(); return null }
            return text?.let(::PendingClipboardAddition).also { text = null }
        }
        @Synchronized override fun close() {
            text?.fill('\u0000'); text = null
            carrier?.fill('\u0000'); carrier = null
            pairedFile?.close()
        }
    }

    class FileReturn(val factor: ByteArray, val use: StegoWordingFile?, val cipherFile: CipherFileUse?) : AutoCloseable {
        override fun close() { factor.fill(0) }
    }

    private val main = Handler(Looper.getMainLooper())
    private var id: String? = null
    private var request: Request? = null
    private var deadline = 0L
    private var file: FileReturn? = null
    private var sourceOwner: Request? = null
    private var keyExportWarning = false
    private var fileEditor: PasteEditorIdentity? = null
    private var fileGeneration = -1L
    private var paste: Request? = null
    private var returnBound = false
    private var enablingSave: Request? = null
    private val settingsObserver = settings.addChangeListener {
        // The one synchronous setting change requested by an authenticated first save owns this handoff.
        if (enablingSave == null || enablingSave !== sourceOwner) close()
    }
    private var observingScreen = false
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { close() }
    }
    private val expire = Runnable { close() }

    @Synchronized fun put(value: Request): String {
        close()
        observeScreen()
        value.generation = generation()
        val token = UUID.randomUUID().toString()
        val now = SystemClock.elapsedRealtime()
        id = token; request = value
        deadline = minOf(now + 30_000, value.cipherSaveDeadline ?: Long.MAX_VALUE)
        main.postDelayed(expire, (deadline - now).coerceAtLeast(0L))
        return token
    }

    @Synchronized fun take(token: String?): Request? {
        // A delayed launch for an older token owns no part of the current handoff.
        if (token == null || token != id) return null
        val value = request ?: return null
        if (SystemClock.elapsedRealtime() >= deadline || value.generation != generation() || !value.validPurpose() ||
            value.cipherPaste != null && !vaultAllowed()) {
            close(); return null
        }
        request = null; id = null; main.removeCallbacks(expire)
        if (value.kind == Kind.FILE && value.editor != null || value.cipherPaste != null ||
            value.cipherSaveDeadline != null) {
            sourceOwner = value
            if (value.cipherSaveDeadline != null) main.postDelayed(expire,
                (value.cipherSaveDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        } else stopObservingScreen()
        return value
    }

    @Synchronized fun discard(token: String) { if (token == id) close() }

    @Synchronized fun cancelSource(source: Request) { if (sourceOwner === source) close() }

    /** Keep only a warning across the return to Settings, never a destination or key. */
    @Synchronized fun abandonKeyExport(write: StegoKeyFileWrite) {
        write.close()
        if (write.hasDispatched) keyExportWarning = true
    }

    @Synchronized fun takeKeyExportWarning(): Boolean = keyExportWarning.also { keyExportWarning = false }

    @Synchronized fun ownsSource(source: Request): Boolean =
        sourceOwner === source && source.generation == generation()

    @Synchronized fun enableForConfirmedSave(source: Request): Boolean {
        val end = source.cipherSaveDeadline ?: return false
        if (!ownsSource(source) || source.kind != Kind.SAVE || source.text != null ||
            SystemClock.elapsedRealtime() >= end) return false
        enablingSave = source
        try { settings.secureClipboardEnabled = true } finally { enablingSave = null }
        return ownsSource(source) && settings.secureClipboardEnabled
    }

    fun readingFile(source: Request) = source.kind == Kind.FILE && ownsSource(source)

    /** A late provider completion cannot replace a newer launch or cross a purpose boundary. */
    @Synchronized fun offerFile(source: Request, factor: ByteArray): Boolean {
        if (sourceOwner !== source || source.kind != Kind.FILE) return false
        if (!readingFile(source) || !source.validPurpose() || factor.size != 32) { close(); return false }
        sourceOwner = null
        fileGeneration = source.generation
        file = FileReturn(factor.copyOf(), source.fileUse, source.cipherFile)
        fileEditor = source.editor
        deadline = SystemClock.elapsedRealtime() + 30_000
        main.postDelayed(expire, 30_000)
        return true
    }

    @Synchronized fun hasCipherFile(): Boolean {
        if (file?.cipherFile == null) return false
        if (SystemClock.elapsedRealtime() >= deadline || fileGeneration != generation()) { close(); return false }
        return true
    }

    fun takeFile(editor: PasteEditorIdentity?): FileReturn? = consumeFile(editor, cipher = false)

    fun takeCipherFile(editor: PasteEditorIdentity?): FileReturn? = consumeFile(editor, cipher = true)

    @Synchronized private fun consumeFile(editor: PasteEditorIdentity?, cipher: Boolean): FileReturn? {
        if (paste != null && (paste?.cipherPaste != null) != cipher) close()
        if (file == null) return null
        if (editor == null || fileEditor != editor || (file?.cipherFile != null) != cipher ||
            SystemClock.elapsedRealtime() >= deadline || fileGeneration != generation()) { close(); return null }
        fileEditor = null; returnBound = false; main.removeCallbacks(expire); stopObservingScreen()
        return file.also { file = null }
    }

    private fun vaultAllowed() = settings.secureClipboardEnabled && settings.stegoDefaults.vaultPaste

    /** A paired file and body are published and consumed together, or discarded together. */
    @Synchronized fun offerCipherPaste(source: Request, value: CharArray, factor: ByteArray? = null): Boolean {
        val use = source.cipherPaste ?: source.cipherFile?.pasteUse()
        val validFile = if (source.cipherFile == null) factor == null else factor?.size == 32
        if (use == null || !validFile || !ownsSource(source) || !source.validPurpose() || !vaultAllowed() ||
            !StegoPastePolicy.accepts(use.target, java.nio.CharBuffer.wrap(value))) {
            value.fill('\u0000')
            cancelSource(source)
            return false
        }
        sourceOwner = null
        val paired = factor?.let { FileReturn(it.copyOf(), null, source.cipherFile) }
        paste = Request(Kind.CARRIER, value, source.editor, use.target, cipherPaste = use, pairedFile = paired)
            .also { it.generation = source.generation }
        deadline = SystemClock.elapsedRealtime() + 30_000
        main.postDelayed(expire, 30_000)
        return true
    }

    /** A foreground authenticated read may populate a new isolated workspace, never an editor. */
    @Synchronized fun offerPaste(value: CharArray, editor: PasteEditorIdentity, target: StegoField,
                                expectedGeneration: Long, carrier: CharArray? = null,
                                wording: StegoWordingProfile? = null): Boolean {
        if (sourceOwner != null || request != null || file != null || paste?.cipherPaste != null ||
            !vaultAllowed() || expectedGeneration != generation() ||
            !StegoPastePolicy.accepts(target, java.nio.CharBuffer.wrap(value))) {
            value.fill('\u0000'); carrier?.fill('\u0000'); return false
        }
        close()
        observeScreen()
        paste = Request(Kind.CARRIER, value, editor, target, carrier, wording).also { it.generation = expectedGeneration }
        deadline = SystemClock.elapsedRealtime() + 30_000
        main.postDelayed(expire, 30_000)
        return true
    }

    fun takePaste(editor: PasteEditorIdentity?) = consumePaste(editor, cipher = false)
    fun takeCipherPaste(editor: PasteEditorIdentity?) = consumePaste(editor, cipher = true)

    @Synchronized private fun consumePaste(editor: PasteEditorIdentity?, cipher: Boolean): Request? {
        val value = paste ?: return null
        if (!vaultAllowed() || (value.cipherPaste != null) != cipher || editor == null || editor != value.editor ||
            SystemClock.elapsedRealtime() >= deadline || value.generation != generation()) {
            close(); return null
        }
        return value.also { paste = null; returnBound = false; main.removeCallbacks(expire); stopObservingScreen() }
    }

    @Synchronized fun observePasteEditor(editor: PasteEditorIdentity?) {
        if (paste != null && paste?.editor != editor || file?.cipherFile != null && fileEditor != editor) close()
        else if (paste != null || file?.cipherFile != null) returnBound = true
    }

    @Synchronized fun cancelPaste() { if (paste != null || file?.cipherFile != null) close() }
    /** More is part of the return path only when the user has moved the intended shortcut there. */
    @Synchronized fun needsMore(hidden: Set<ToolbarAction>): Boolean {
        if (!returnBound) return false
        val action = when {
            hasCipherFile() -> ToolbarAction.CIPHER
            !hasPaste() -> return false
            paste?.cipherPaste != null -> ToolbarAction.CIPHER
            else -> ToolbarAction.STEGO
        }
        return action in hidden
    }
    @Synchronized fun leavePasteEditor() { if (returnBound) close() }
    @Synchronized fun hasPaste(): Boolean {
        if (paste != null && (!settings.secureClipboardEnabled || !settings.stegoDefaults.vaultPaste || SystemClock.elapsedRealtime() >= deadline ||
            paste?.generation != generation())) close()
        return paste != null
    }

    @Synchronized override fun close() {
        main.removeCallbacks(expire)
        request?.close(); request = null; id = null
        sourceOwner?.close(); sourceOwner = null
        file?.close(); file = null; fileEditor = null
        paste?.close(); paste = null; returnBound = false
        stopObservingScreen()
    }

    private fun observeScreen() {
        if (observingScreen) return
        ContextCompat.registerReceiver(context, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        observingScreen = true
    }
    private fun stopObservingScreen() {
        if (!observingScreen) return
        context.unregisterReceiver(screenOff); observingScreen = false
    }
    fun destroy() { close(); settingsObserver.close() }
}
