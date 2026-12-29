package dev.zeroinput.ime.textstego

import android.os.Handler
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.AppGraph
import dev.zeroinput.ime.R
import dev.zeroinput.ime.clipboard.PasteEditorIdentity
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.textstego.StegoHandoff.Kind
import dev.zeroinput.ime.textstego.StegoHandoff.Request
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.StegoAction
import dev.zeroinput.ime.ui.StegoField
import dev.zeroinput.ime.ui.ZeroInputView

/** The two protected panels share one keyboard route, never a draft or a file return. */
internal class KeyboardMessageWorkspace(
    private val graph: () -> AppGraph,
    main: Handler,
    private val view: ZeroInputView,
    canUse: () -> Boolean,
    commitTarget: () -> ((String) -> Boolean)?,
    notifyUser: (Int) -> Unit,
    private val readSelection: () -> Unit,
    private val editor: () -> PasteEditorIdentity?,
    private val launch: (Request) -> Unit,
) : AutoCloseable {
    private val stego = StegoWorkspace(graph, main, view, canUse,
        commitTarget, notifyUser, ::source,
        onSave = { launch(Request(Kind.SAVE, it)) },
        openLocalNote = { launch(Request(Kind.LOCAL_NOTE, it)) })
    private val cipher = CipherWorkspace(graph, main, view, canUse, commitTarget, notifyUser, readSelection,
        pickFile = { launch(Request(Kind.FILE, editor = editor(), cipherFile = it)) },
        readVault = { use, field ->
            val identity = editor()
            if (identity == null) notifyUser(R.string.cipher_unavailable)
            else launch(Request(Kind.VAULT, editor = identity, target = field, cipherPaste = use))
        },
        saveResult = { text, deadline -> launch(Request(Kind.SAVE, text, cipherSaveDeadline = deadline)) })
    private var transferring: CharArray? = null

    /** Borrowed only during the synchronous visibility callback. The caller wipes the array. */
    fun showCipher(chars: CharArray?) {
        if (transferring != null) return
        transferring = chars
        try { view.openCipher() } finally { transferring = null }
    }

    fun prepareOpening(clear: () -> Unit): Boolean = stego.prepareOpening(clear)

    fun open(language: InputLanguage, chinese: ChineseInputOptions) {
        val handoff = graph().stegoHandoff
        val identity = editor()
        if (view.isCipherOpen) {
            val transfer = transferring
            transferring = null
            if (transfer != null) handoff.cancelPaste()
            handoff.takeCipherPaste(identity).use { paste ->
                (paste?.pairedFile ?: handoff.takeCipherFile(identity)).use { file ->
                    cipher.open(language, chinese, transfer, file, paste)
                }
            }
            return
        }
        val file = handoff.takeFile(identity)
        val paste = handoff.takePaste(identity)
        try {
            val carrier = paste?.let { if (it.target == StegoField.CARRIER) it.text else it.carrier }?.let(::String)
            stego.open(language, chinese, carrier, file?.factor, wording = paste?.wording, fileUse = file?.use)
            if (paste != null && paste.target != StegoField.CARRIER)
                paste.text?.let { stego.pasteText(paste.target, String(it)) }
        } finally { file?.close(); paste?.close() }
    }

    private fun source(action: StegoAction) {
        if (view.isCipherOpen) return
        if (action == StegoAction.SELECTION) return readSelection()
        val kind = if (action == StegoAction.KEY_FILE) Kind.FILE else Kind.VAULT
        val field = when (action) {
            StegoAction.VAULT_COVER -> StegoField.COVER
            StegoAction.VAULT_SECRET -> StegoField.SECRET
            else -> StegoField.CARRIER
        }
        launch(Request(kind, editor = editor(), target = field,
            carrier = if (action == StegoAction.VAULT_COVER) stego.detachedCarrierForPaste() else null,
            wording = stego.wordingProfile, fileUse = if (kind == Kind.FILE) stego.wordingFileUse() else null))
    }

    val acceptsUnmarkedCarrier get() = view.isCipherOpen || stego.acceptsUnmarkedCarrier
    fun selectionAuthorization() = if (view.isCipherOpen) cipher.selectionAuthorization() else stego.selectionAuthorization()
    fun importCarrier(text: String) = if (view.isCipherOpen) cipher.importCarrier(text) else stego.importCarrier(text)
    fun type(action: KeyboardAction) {
        if (dismissOptions()) return
        if (view.isCipherOpen) cipher.type(action) else stego.type(action)
    }

    fun command(command: InputCommand) {
        if (dismissOptions()) return
        if (view.isCipherOpen) cipher.command(command) else stego.command(command)
    }

    fun clearComposition(): Boolean {
        if (dismissOptions()) return true
        return if (view.isCipherOpen) cipher.clearComposition() else stego.clearComposition()
    }

    fun dismissOptions(): Boolean {
        val dismissed = if (view.isCipherOpen) cipher.dismissOptions() else stego.dismissOptions()
        // The dialog leaves the editor focused. Retire the whole press, including hardware repeats.
        if (dismissed) view.cancelPendingGestures()
        return dismissed
    }

    fun invalidate() { cipher.invalidate(); stego.invalidate() }
    override fun close() {
        transferring = null
        cipher.close()
        stego.close()
    }
}
