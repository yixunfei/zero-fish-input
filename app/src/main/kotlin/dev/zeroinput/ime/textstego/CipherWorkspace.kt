package dev.zeroinput.ime.textstego

import android.os.Handler
import android.os.SystemClock
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.ChineseKeyboardLayout
import dev.zeroinput.engine.api.DoublePinyinScheme
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.AppGraph
import dev.zeroinput.ime.R
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.core.stego.StegoOperationGate
import dev.zeroinput.ime.core.stego.StegoOperationGate.Phase
import dev.zeroinput.ime.input.LocalDraftInput
import dev.zeroinput.ime.ui.*
import dev.zeroinput.security.message.*
import java.lang.ref.WeakReference
import java.nio.CharBuffer
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/** Only encrypted output has an editor target. Vault reads and writes use separate foreground approvals. */
internal class CipherWorkspace(
    private val graph: () -> AppGraph,
    private val main: Handler,
    private val view: ZeroInputView,
    private val canUse: () -> Boolean,
    private val commitTarget: () -> ((String) -> Boolean)?,
    private val notifyUser: (Int) -> Unit,
    private val readSelection: () -> Unit,
    private val pickFile: (CipherFileUse) -> Unit,
    private val readVault: (CipherPasteUse, StegoField) -> Unit,
    private val saveResult: (CharArray, Long) -> Unit,
) : AutoCloseable {
    private val gate = StegoOperationGate(SystemClock::elapsedRealtime)
    @Volatile private var active = AtomicBoolean(false)
    @Volatile private var pending: StegoCryptoOperation? = null
    private var generation = 0L
    private var interaction = 0L
    private var target: ((String) -> Boolean)? = null
    private val dialogs = StegoOptionsDialog(view, ::editable) { interaction }
    private val credential = CipherCredential()
    private var factor: ByteArray? = null
    private var result: CharArray? = null
    private var options = CipherOptions()
    private var draft: LocalDraftInput? = null
    private var language = InputLanguage.CHINESE
    private var chinese = ChineseInputOptions()
    private var caret: DraftCaretUi? = null
    private var renderedField: StegoField? = null
    private var state: InputSessionState? = null
    private var keyInput = false
    private var reveal = false
    private var startExpanded = false
    private var notice: Int? = null
    private var preparing = false
    private val panel get() = view.cipherPanel
    private val bodyField get() = if (options.decrypt) StegoField.CARRIER else StegoField.SECRET
    private val expire = object : Runnable {
        override fun run() {
            if (!current()) {
                val expired = active.get() && !gate.current()
                close()
                if (view.isCipherOpen) view.closeAuxiliaryInput()
                if (expired) notifyUser(R.string.cipher_expired)
            } else main.postDelayed(this, minOf(1_000L, gate.remainingMillis()))
        }
    }

    fun open(language: InputLanguage, chinese: ChineseInputOptions, transfer: CharArray?,
             file: StegoHandoff.FileReturn?, paste: StegoHandoff.Request?) {
        close()
        if (!view.isCipherOpen || !canUse()) return
        this.language = language
        this.chinese = chinese.copy(keyboardLayout = ChineseKeyboardLayout.FULL, doublePinyinScheme = DoublePinyinScheme.OFF)
        generation = graph().secureClipboard.captureGeneration()
        val owner = AtomicBoolean(true)
        active = owner
        options = CipherOptions(file?.cipherFile)
        val use = paste?.cipherPaste
        if (paste != null) {
            if (use == null || transfer != null || paste.generation != generation ||
                paste.target != (if (use.decrypt) StegoField.CARRIER else StegoField.SECRET) ||
                !use.format.supports(use.mode) || file != null &&
                file.cipherFile != CipherFileUse(use.format, use.mode, use.decrypt)) {
                view.closeAuxiliaryInput()
                return
            }
            options.format = use.format
            options.mode = use.mode
            options.decrypt = use.decrypt
        }
        factor = file?.factor?.copyOf()
        startExpanded = transfer != null
        gate.open()
        panel.onAction = { if (active === owner) act(it) }
        panel.onCaret = { if (active === owner) type(it) }
        main.postDelayed(expire, 1000)
        startDraft()
        if (active !== owner || !current()) return
        if (paste != null) {
            val value = paste.text
            if (value == null || !graph().settings.secureClipboardEnabled || !graph().settings.stegoDefaults.vaultPaste) {
                view.closeAuxiliaryInput()
                return
            }
            pasteBody(CharBuffer.wrap(value))
        }
        if (transfer != null && transfer.isNotEmpty()) {
            if (options.decrypt || draft?.replaceCommittedText(CharBuffer.wrap(transfer)) != true) {
                notifyUser(R.string.cipher_draft_too_long)
                view.closeAuxiliaryInput()
                return
            }
            keyInput = options.mode != MessageCredentialMode.KEY_FILE
        }
        render()
    }

    private fun startDraft() {
        draft?.close()
        caret = null
        state = null
        keyInput = false
        reveal = false
        val field = bodyField
        val input = LocalDraftInput(graph, main::post, main::removeCallbacks,
            render = { _, _, snapshot -> state = snapshot; render() },
            maxChars = StegoPastePolicy.maxChars(field),
            onLengthLimit = {
                if (!preparing) {
                    reveal = false
                    feedback(bodyLimitNotice())
                }
            },
            renderCaret = { caret = it }, maxUtf8Bytes = StegoPastePolicy.maxBytes(field),
            emitCommittedText = false, preserveTextOnRejectedBackspace = true)
        draft = input
        input.start(if (options.decrypt) InputLanguage.ENGLISH else language, chinese)
    }

    private fun current() = active.get() && view.isCipherOpen && gate.current() && canUse() &&
        generation == graph().secureClipboard.captureGeneration()

    private fun editable() = current() && gate.phase == Phase.EDITING
    private fun touch() { interaction++; gate.touch(); notice = null }
    private fun feedback(id: Int) { notice = id; notifyUser(id) }
    private fun bodyLimitNotice(): Int = when {
        !options.decrypt -> R.string.stego_secret_length_limit
        draft?.lengthLimit == LocalDraftInput.LengthLimit.UTF8_BYTES -> R.string.cipher_carrier_bytes_limit
        else -> R.string.cipher_carrier_chars_limit
    }

    private fun fieldError(id: Int, credentialField: Boolean = false) {
        keyInput = credentialField
        reveal = false
        notice = id
        // Focus and cancel held keys before asking the user to press Backspace.
        render()
        notifyUser(id)
    }

    fun dismissOptions() = dialogs.dismissShowing()

    fun type(action: KeyboardAction) {
        if (!editable() || preparing) return
        if (action is KeyboardAction.MoveDraftCaret && (keyInput || !options.decrypt && !reveal ||
                draft?.canMoveCaret(action) != true)) return
        touch()
        if (keyInput) {
            reveal = false
            credential.edit(action)
            if (credential.blocked) feedback(R.string.cipher_key_limit)
            render()
        } else draft?.handle(action)
    }

    fun command(command: InputCommand) {
        if (editable() && !preparing && !keyInput) { touch(); draft?.command(command) }
    }

    fun clearComposition(): Boolean = editable() && !keyInput && draft?.clearComposition() == true

    fun selectionAuthorization(): (() -> Boolean)? {
        if (!editable() || !options.decrypt) return null
        val owner = active
        val revision = interaction
        return { active === owner && editable() && revision == interaction }
    }

    fun importCarrier(value: String): Boolean {
        if (!editable() || !options.decrypt) return false
        val requirements = inspect(value) ?: return false
        if (draft?.replaceCommittedText(value) != true) return false
        touch()
        credential.clear()
        reveal = false
        options.mode = requirements.mode
        keyInput = options.mode != MessageCredentialMode.KEY_FILE
        render()
        return true
    }

    private fun inspect(text: String): MessageRequirements? = try {
        options.format.requirements(text, options.mode)
    } catch (_: MessageFailure) {
        fieldError(R.string.cipher_invalid)
        null
    }

    private fun choosePaste() {
        val settings = graph().settings
        val defaults = settings.stegoDefaults
        val sources = buildList {
            if (defaults.vaultPaste && settings.secureClipboardEnabled) add(R.string.stego_paste_vault)
            if (defaults.systemPaste) add(R.string.stego_paste_system)
        }
        if (sources.isEmpty()) return feedback(R.string.cipher_paste_unavailable)
        val field = bodyField
        dialogs.choose(R.string.stego_paste_title, sources.map(view.context::getString)) { index ->
            if (!editable() || field != bodyField) return@choose
            if (sources[index] == R.string.stego_paste_system) {
                if (settings.stegoDefaults.systemPaste) pasteSystem(field)
            } else {
                val navigate = {
                    if (editable() && settings.secureClipboardEnabled && settings.stegoDefaults.vaultPaste) {
                        readVault(CipherPasteUse(options.format, options.mode, options.decrypt), field)
                    }
                }
                if (options.mode.file) dialogs.message(R.string.cipher_paste_with_file)
                else if (credential.value().isNotEmpty() || draft?.length != 0 || state?.snapshot?.isComposing == true)
                    dialogs.confirm(R.string.cipher_paste_replaces_draft, navigate)
                else navigate()
            }
        }
    }

    private fun pasteSystem(field: StegoField) {
        val token = gate.begin() ?: return
        val lease = StegoCryptoOperation(token, SystemClock.elapsedRealtime() + 30_000)
        pending = lease
        val alive = active
        val vault = graph().secureClipboard
        val expected = generation
        render()
        try {
            StegoSystemPaste.enqueue(view.context.applicationContext, field, lease, main, WeakReference(this),
                { alive.get() && expected == vault.captureGeneration() }, CipherWorkspace::acceptSystemPaste)
        } catch (_: RejectedExecutionException) {
            lease.close()
            pending = null
            gate.fail(token)
            feedback(R.string.stego_worker_busy)
            render()
        }
    }

    private fun acceptSystemPaste(lease: StegoCryptoOperation, field: StegoField) {
        if (pending !== lease) { lease.close(); return }
        if (!current() || !gate.accepts(lease.token)) {
            close()
            if (view.isCipherOpen) view.closeAuxiliaryInput()
            return
        }
        pending = null
        gate.fail(lease.token)
        lease.take().use { delivery ->
            lease.close()
            val text = delivery?.result
            when {
                field != bodyField || !graph().settings.stegoDefaults.systemPaste -> feedback(R.string.stego_paste_failed)
                text == null -> feedback(R.string.stego_system_paste_no_text)
                else -> pasteBody(CharBuffer.wrap(text))
            }
        }
        render()
    }

    private fun pasteBody(text: CharSequence) {
        if (!editable()) return
        if (!StegoPastePolicy.accepts(bodyField, text)) return feedback(R.string.stego_paste_failed)
        reveal = false
        if (options.decrypt) {
            importCarrier(text.toString())
        } else if (draft?.replaceCommittedText(text) == true) {
            touch()
            keyInput = false
        } else feedback(R.string.stego_paste_failed)
    }

    private fun saveDecrypted() {
        val text = result ?: return
        if (text.all(Char::isWhitespace)) return feedback(R.string.cipher_blank_result)
        val deadline = SystemClock.elapsedRealtime() + gate.remainingMillis()
        if (!current() || !gate.consume(Phase.RESULT)) return
        result = null
        saveResult(text, deadline)
    }

    private fun act(action: CipherAction) {
        if (action == CipherAction.CLOSE && view.isCipherOpen) {
            close()
            view.returnToKeyboard()
            return
        }
        if (!current() || preparing || gate.phase == Phase.WORKING) return
        if (gate.phase == Phase.RESULT) {
            when (action) {
                CipherAction.REVEAL -> reveal = !reveal
                CipherAction.SAVE -> return saveDecrypted()
                CipherAction.EDIT -> {
                    clearResult()
                    gate.edit()
                    reveal = false
                    keyInput = false
                }
                else -> return
            }
            render()
            return
        }
        touch()
        if (action != CipherAction.REVEAL) reveal = false
        when (action) {
            CipherAction.ENCRYPT, CipherAction.DECRYPT -> {
                val decrypt = action == CipherAction.DECRYPT
                if (options.decrypt != decrypt) {
                    clearFactors()
                    options.decrypt = decrypt
                    startDraft()
                }
            }
            CipherAction.ENHANCED -> switchFormat(CipherFormat.ENHANCED)
            CipherAction.JWE -> switchFormat(CipherFormat.JWE)
            CipherAction.XIANYU -> switchFormat(CipherFormat.XIANYU)
            CipherAction.BODY -> keyInput = false
            CipherAction.CREDENTIAL -> keyInput = options.mode != MessageCredentialMode.KEY_FILE
            CipherAction.REVEAL -> if (!options.decrypt || keyInput) reveal = !reveal
            CipherAction.CLEAR -> if (keyInput) credential.clear() else draft?.clear()
            CipherAction.CREDENTIAL_MODE -> chooseCredential()
            CipherAction.KEY_FILE -> if (options.mode.file) dialogs.confirm(R.string.cipher_file_warning) {
                val use = CipherFileUse(options.format, options.mode, options.decrypt)
                if (use.supported && editable()) pickFile(use)
            }
            CipherAction.KEY_BITS -> if (!options.decrypt && options.random && options.format == CipherFormat.ENHANCED) {
                dialogs.choose(R.string.stego_settings_bits, CipherOptions.bits.map {
                    view.context.getString(R.string.stego_settings_bit_choice, it)
                }) {
                    if (options.keyBits != CipherOptions.bits[it]) credential.clear()
                    options.keyBits = CipherOptions.bits[it]
                    render()
                }
            }
            CipherAction.GENERATE_KEY -> if (!options.decrypt && options.random) enqueue(null)
            CipherAction.ALGORITHMS -> options.chooseAlgorithms(dialogs, ::render)
            CipherAction.COST -> if (options.cost.isNotEmpty()) dialogs.cost(options.layers, ::render)
            CipherAction.SELECTION -> if (options.decrypt) readSelection()
            CipherAction.PASTE -> choosePaste()
            CipherAction.RUN -> prepare()
            CipherAction.CLOSE, CipherAction.EDIT, CipherAction.SAVE -> return
        }
        render()
    }

    private fun switchFormat(format: CipherFormat) {
        if (format == options.format) return
        clearFactors()
        options = CipherOptions().also { it.format = format; it.decrypt = options.decrypt }
        keyInput = false
    }

    private fun chooseCredential() {
        val choices = MessageCredentialMode.entries.filter(options.format::supports)
        dialogs.choose(R.string.stego_credential_mode, choices.map {
            view.context.getString(StegoOptions.MODE_LABELS[it.ordinal])
        }) {
            val mode = choices[it]
            if (options.mode != mode) {
                credential.clear()
                if (!mode.file) { factor?.fill(0); factor = null }
                options.mode = mode
            }
            keyInput = mode != MessageCredentialMode.KEY_FILE
            render()
        }
    }

    private fun prepare(approved: MessageKdf? = null) {
        if (preparing || !editable()) return
        val owner = active
        preparing = true
        try {
            val input = draft ?: return
            val body = input.submittedChars() ?: run {
                if (owner === active && editable()) fieldError(
                    if (input.submissionBlockReason == LocalDraftInput.SubmissionBlockReason.LENGTH_LIMIT)
                        bodyLimitNotice() else R.string.stego_composition_unfinished)
                return
            }
            try {
                if (owner !== active || !editable()) return
                if (body.isEmpty()) return fieldError(if (options.decrypt) R.string.cipher_invalid else R.string.stego_secret_required)
                val kdf = if (options.decrypt) {
                    val required = inspect(String(body)) ?: return
                    if (required.mode != options.mode) {
                        clearFactors()
                        options.mode = required.mode
                        return fieldError(R.string.cipher_credential_changed,
                            credentialField = options.mode != MessageCredentialMode.KEY_FILE)
                    }
                    required.kdf
                } else options.kdf
                if (options.mode.file && factor == null) return feedback(R.string.stego_file_missing)
                if (credential.blocked) return fieldError(R.string.cipher_key_limit, credentialField = true)
                if (options.mode != MessageCredentialMode.KEY_FILE && credential.value().isEmpty()) {
                    return fieldError(R.string.cipher_missing_key, credentialField = true)
                }
                if (kdf != MessageKdf.NONE && !StegoOptions.available(kdf)) return feedback(R.string.stego_memory_unavailable)
                if (kdf != MessageKdf.NONE && kdf != MessageKdf.STANDARD && kdf != approved) {
                    dialogs.confirm(R.string.stego_cost_warning) {
                        if (owner === active && editable()) { prepare(kdf); render() }
                    }
                    return
                }
                if (!options.decrypt) target = commitTarget() ?: return feedback(R.string.cipher_unavailable)
                enqueue(CipherRequest(options.format, options.mode, kdf, options.layers.stages.toList(),
                    options.suite, options.decrypt, body.copyOf(), credential.copy(), factor?.takeIf { options.mode.file }?.copyOf()))
            } finally { body.fill('\u0000') }
        } finally { preparing = false }
    }

    private fun enqueue(request: CipherRequest?) {
        val token = gate.begin() ?: run { request?.close(); target = null; return }
        val lease = StegoCryptoOperation(token, SystemClock.elapsedRealtime() + gate.remainingMillis())
        pending = lease
        val task = CipherCryptoTask(lease, WeakReference(this), main, request, options.keyBits)
        try {
            StegoCryptoWorker.executor.execute(task)
        } catch (_: RejectedExecutionException) {
            pending = null
            target = null
            task.close()
            lease.close()
            gate.fail(token)
            feedback(R.string.stego_worker_busy)
        }
    }

    fun publish(lease: StegoCryptoOperation, generated: Boolean) {
        if (pending !== lease) { lease.close(); return }
        pending = null
        val commit = target
        target = null
        if (!current() || !gate.accepts(lease.token)) {
            lease.close()
            close()
            if (view.isCipherOpen) view.closeAuxiliaryInput()
            return
        }
        val delivery = lease.take()
        lease.close()
        try {
            when {
                delivery == null || delivery.encoded == null && delivery.result == null -> {
                    gate.fail(lease.token)
                    feedback(delivery?.failure ?: R.string.stego_failed)
                }
                generated -> {
                    gate.fail(lease.token)
                    credential.generated(requireNotNull(delivery.result))
                    keyInput = true
                    reveal = false
                    notice = R.string.stego_random_key_help
                }
                options.decrypt && gate.complete(lease.token, true) -> {
                    clearFactors()
                    result = delivery.result
                    delivery.result = null
                    keyInput = false
                    reveal = false
                    draft?.clear()
                }
                !options.decrypt && gate.complete(lease.token, false) -> {
                    val encoded = delivery.encoded ?: return
                    if (!current() || !gate.consume(Phase.PREVIEW)) return
                    // Consume before entering the host. Never replay an edit with an unknown outcome.
                    val owner = active
                    val accepted = try { commit?.invoke(encoded) == true } catch (_: RuntimeException) { false }
                    if (active === owner) {
                        close()
                        if (view.isCipherOpen) view.returnToKeyboard()
                        if (!accepted) notifyUser(R.string.stego_commit_failed)
                    }
                    return
                }
            }
        } finally { delivery?.close() }
        render()
    }

    private fun displayBody(): StegoFieldUi {
        result?.let { return StegoFieldUi(if (reveal) String(it) else mask(it.size)) }
        val input = draft ?: return StegoFieldUi("")
        if (!options.decrypt && (keyInput || !reveal)) return StegoFieldUi(mask(input.length))
        val text = input.committedText()
        val preedit = state?.snapshot?.composition.orEmpty()
        val offset = caret?.offset?.coerceIn(0, text.length) ?: text.length
        val display = if (preedit.isEmpty()) text else StringBuilder(text).insert(offset, preedit).toString()
        return StegoFieldUi(display, if (keyInput) null else caret, preedit.length)
    }

    private fun mask(size: Int) = "•".repeat(size.coerceAtMost(32))

    private fun render() {
        if (!current()) return
        val busy = gate.phase == Phase.WORKING
        val finished = gate.phase == Phase.RESULT
        // A held key belongs to exactly one field in one editing phase.
        val field = if (keyInput) StegoField.CREDENTIAL else bodyField
        val editableField = field.takeUnless { busy || finished }
        if (renderedField != editableField) {
            renderedField = editableField
            view.cancelPendingGestures()
        }
        val displayedKey = if (reveal && keyInput && !busy) credential.value().toString() else mask(credential.value().length)
        val message = when {
            finished -> R.string.cipher_local_result
            busy -> R.string.stego_busy
            notice != null -> notice
            !keyInput && draft?.lengthLimit != null -> bodyLimitNotice()
            keyInput && credential.blocked -> R.string.cipher_key_limit
            !options.decrypt && options.mode.password && weakStegoPassphrase(credential.value()) -> R.string.stego_weak_passphrase
            keyInput -> if (options.random) R.string.cipher_random_help else R.string.stego_credential_input_help
            options.decrypt -> R.string.cipher_open_help
            else -> R.string.cipher_help
        }
        panel.render(CipherUiState(
            format = options.format, decrypt = options.decrypt,
            field = field,
            body = displayBody(), credential = displayedKey, revealed = reveal,
            credentialMode = view.context.getString(StegoOptions.MODE_LABELS[options.mode.ordinal]),
            fileRequired = options.mode.file, fileReady = factor != null,
            randomKey = options.random, credentialRequired = options.mode != MessageCredentialMode.KEY_FILE,
            keyBits = options.keyBits, algorithms = if (options.decrypt) "" else options.algorithms, cost = options.cost,
            busy = busy, result = finished, status = message?.let(view.context::getString).orEmpty(),
            startExpanded = startExpanded,
        ))
        view.renderTextStegoInput(if (busy || finished || keyInput) null else state, readOnly = finished)
    }

    private fun clearResult() { result?.fill('\u0000'); result = null }
    private fun clearFactors() {
        factor?.fill(0)
        factor = null
        credential.clear()
    }

    fun invalidate() {
        val owner = active
        owner.set(false)
        val lease = pending
        if (active === owner) lease?.close()
        main.post { if (active === owner) close() }
    }

    override fun close() {
        active.set(false)
        active = AtomicBoolean(false)
        main.removeCallbacks(expire)
        gate.close()
        pending?.close()
        pending = null
        target = null
        dialogs.close()
        clearResult()
        clearFactors()
        reveal = false
        keyInput = false
        notice = null
        state = null
        renderedField = null
        caret = null
        if (draft != null) {
            draft?.close()
            draft = null
            panel.clear()
            panel.onAction = {}
            panel.onCaret = {}
        }
    }
}
