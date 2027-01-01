package dev.zeroinput.ime.input

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.AppGraph
import dev.zeroinput.ime.EngineWarmupCoordinator
import dev.zeroinput.ime.EngineWarmupRequest
import dev.zeroinput.ime.EngineWarmupResult
import dev.zeroinput.ime.EngineWarmupResultDelivery
import dev.zeroinput.ime.core.EditorConnection
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.core.InputSessionController
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import dev.zeroinput.ime.ui.KeyboardAction
import java.nio.CharBuffer

/** A separate conversion session whose only commit target is a bounded memory draft. */
internal class LocalDraftInput(
    private val graph: () -> AppGraph,
    private val post: (Runnable) -> Boolean,
    private val removePosted: (Runnable) -> Unit,
    private val render: (committed: String, preedit: String, state: InputSessionState) -> Unit,
    private val maxChars: Int,
    private val multiline: Boolean = true,
    private val maskCommitted: Boolean = false,
    private val onLengthLimit: () -> Unit = {},
    private val renderCaret: (dev.zeroinput.ime.ui.DraftCaretUi) -> Unit = {},
    private val maxUtf8Bytes: Int? = null,
    private val emitCommittedText: Boolean = true,
    private val preserveTextOnRejectedBackspace: Boolean = false,
) : AutoCloseable {
    private val text = StringBuilder(if (maskCommitted) maxChars else 16)
    private var caret = 0
    private var caretRevision = 0L
    // Conversion renders several times. Only a new edit or masking change supersedes
    // the operation that requested conversion, even when the controller is reused.
    var editRevision = 0L
        private set
    private var hiddenPrefix = 0
    private var displayedPrefix = 0
    enum class LengthLimit { CHARACTERS, UTF8_BYTES }
    private var pendingLimit: LengthLimit? = null
    private var rejectedDirectLimit: LengthLimit? = null
    val lengthLimit: LengthLimit? get() = pendingLimit ?: rejectedDirectLimit
    private val lengthLimitReached get() = lengthLimit != null
    var showFullPrivateDraft = false
        private set
    private var controller: InputSessionController? = null
    private var warmup: EngineWarmupCoordinator? = null
    private var pendingWarmup: Pair<Long, EngineWarmupRequest>? = null
    private var delivery: EngineWarmupResultDelivery? = null
    private var runtimeObserver: AutoCloseable? = null
    private var generation = 0L
    val sessionRevision: Long? get() = if (controller == null) null else generation
    private var retryWhenIdle = false
    private var idleRetries = 0
    var chineseOptions: ChineseInputOptions = ChineseInputOptions()
        private set

    init { require(maxChars in 1..65_536) }

    fun start(language: InputLanguage, options: ChineseInputOptions = ChineseInputOptions()) {
        val session = retireSession()
        if (session != generation) return
        val owner = graph()
        if (session != generation) return
        chineseOptions = options
        val input = InputSessionController(
            connection = DraftConnection(), engineProvider = { owner.createDraftEngine(it, chineseOptions) },
            personalization = NoPersonalization,
            deferHeavyEngineCreation = true,
            onStateChanged = { state ->
                if (generation == session) {
                    if (state.directCommitFailure != null && state.commitFailure == null && !state.snapshot.isComposing)
                        retainRejectedDirectInput()
                    emit(state)
                }
            },
        )
        controller = input
        input.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, language,
            PrivacyConfiguration(learningEnabled = false))
        if (controller !== input) return
        val handoff = EngineWarmupResultDelivery(post, removePosted = removePosted) { result ->
            if (session == generation && pendingWarmup?.first == result.ticket) {
                pendingWarmup = null
                handleWarmupResult(input, result)
            }
        }
        delivery = handoff
        warmup = EngineWarmupCoordinator(owner.engineExecutor, owner::prepareEngine, handoff::offer)
        val observer = owner.rime.runtime.addStateListener { state ->
            if (state == dev.zeroinput.engine.rime.RimeRuntimeState.READY) post(Runnable {
                if (session == generation && controller?.state?.language == InputLanguage.CHINESE) prepare()
            })
        }
        // Registration reports the current runtime state synchronously.
        if (controller !== input) {
            observer.close()
            return
        }
        runtimeObserver = observer
        prepare()
    }

    /** Check before edit side effects and again on dispatch after any host callbacks. */
    fun canMoveCaret(request: KeyboardAction.MoveDraftCaret): Boolean {
        val input = controller ?: return false
        return request.revision == caretRevision && input.state.commitFailure == null &&
            request.offset in displayedPrefix..(displayedPrefix + text.length - hiddenPrefix)
    }

    fun handle(action: KeyboardAction) {
        if (action == KeyboardAction.Backspace) return command(InputCommand.Backspace)
        val input = controller ?: return
        if (action is KeyboardAction.MoveDraftCaret && !canMoveCaret(action)) return
        val revision = ++editRevision
        val recovering = input.state.commitFailure != null
        when (action) {
            is KeyboardAction.MoveDraftCaret -> moveCaret(action.offset)
            is KeyboardAction.Text -> input.handle(InputCommand.Text(action.value, action.capsLock))
            is KeyboardAction.LiteralText -> input.handle(InputCommand.LiteralText(action.value, action.mayExtendPinyin))
            is KeyboardAction.PairedText -> input.handle(InputCommand.PairedText(action.opening, action.closing))
            KeyboardAction.InsertPinyinSeparator -> input.handle(InputCommand.InsertPinyinSeparator)
            KeyboardAction.SelectSyllable -> input.handle(InputCommand.SelectSyllable)
            KeyboardAction.Space -> input.handle(InputCommand.Space)
            KeyboardAction.Enter -> input.handle(InputCommand.Enter)
            KeyboardAction.SwitchLanguage -> input.switchLanguage()
            else -> Unit
        }
        if (revision != editRevision) return
        if (action == KeyboardAction.SwitchLanguage) prepare()
        if (revision != editRevision) return
        if (recovering && input.state.commitFailure == null && !input.state.snapshot.isComposing) pendingLimit = null
        // Editor fallbacks (notably deleting committed text) run after the
        // controller publishes its engine snapshot. Publish the final draft too.
        emit(input.state)
        resumePreparation()
    }

    fun command(command: InputCommand) {
        val input = controller ?: return
        val revision = ++editRevision
        val backspace = command == InputCommand.Backspace
        if (backspace && cancelRejectedDirectInput()) return
        // A rejected raw spelling stays editable without a pending candidate.
        val recovering = input.state.commitFailure != null || (backspace && input.state.snapshot.isComposing)
        input.handle(command)
        if (revision != editRevision) return
        if (recovering && input.state.commitFailure == null && !input.state.snapshot.isComposing) pendingLimit = null
        emit(input.state)
        resumePreparation()
    }

    // A literal or paired edit has no pending candidate. A later successful commit
    // may clear a recoverable engine failure, but cannot acknowledge this rejection.
    private fun retainRejectedDirectInput() {
        if (pendingLimit == null) return
        rejectedDirectLimit = pendingLimit
        pendingLimit = null
    }

    private fun cancelRejectedDirectInput(): Boolean {
        val state = controller?.state ?: return false
        if (rejectedDirectLimit == null) return false
        rejectedDirectLimit = null
        // Ordinary drafts still delete on Backspace. Only protected fields
        // consume the first press without modifying the accepted text.
        if (!preserveTextOnRejectedBackspace) return false
        emit(state)
        resumePreparation()
        return true
    }

    private fun moveCaret(displayOffset: Int) {
        var offset = displayOffset - displayedPrefix + hiddenPrefix
        val previousCaret = caret
        val previousLength = text.length
        if (!finishComposition()) return
        // A tap on the preedit follows the converted text, including any newly joined marks.
        if (offset == previousCaret && text.length != previousLength) return
        if (offset > previousCaret) offset += text.length - previousLength
        caret = UnicodeDeletionBoundary.caretAtOrBefore(text, offset)
    }

    fun clearComposition(): Boolean {
        val input = controller ?: return false
        val composing = input.state.snapshot.isComposing
        if (composing) {
            editRevision++
            pendingLimit = null
            input.reset()
        }
        resumePreparation()
        return composing
    }

    fun clear() {
        wipeText()
        controller?.reset()
        resumePreparation()
    }

    /** An empty draft is valid when temporarily replacing it with a conversation title. */
    fun submittedText(): String? = if (finishComposition()) text.toString() else null

    fun submittedChars(): CharArray? {
        if (!finishComposition()) return null
        return CharArray(text.length).also { text.getChars(0, text.length, it, 0) }
    }

    enum class SubmissionBlockReason { LENGTH_LIMIT, UNFINISHED_COMPOSITION }

    /** Inspect after submission: finishing composition can itself hit the budget. */
    val submissionBlockReason: SubmissionBlockReason?
        get() = when {
            lengthLimitReached -> SubmissionBlockReason.LENGTH_LIMIT
            controller?.state?.snapshot?.isComposing == true -> SubmissionBlockReason.UNFINISHED_COMPOSITION
            else -> null
        }

    fun togglePrivateDraftVisibility() {
        editRevision++
        showFullPrivateDraft = !showFullPrivateDraft
        refreshDisplay()
    }

    fun refreshDisplay() {
        controller?.state?.let(::emit)
    }

    private fun finishComposition(): Boolean {
        val input = controller ?: return false
        if (rejectedDirectLimit != null) {
            if (!preserveTextOnRejectedBackspace) onLengthLimit()
            return false
        }
        val revision = editRevision
        // Some engines select one syllable at a time. Bound conversion by the
        // draft budget and stop if an engine fails to advance its preedit.
        var remaining = maxChars
        while (remaining-- > 0 && input.state.snapshot.isComposing) {
            val before = input.state.snapshot
            // Only an explicit English Space or candidate tap requests a word separator.
            if (input.state.language == InputLanguage.ENGLISH || before.candidates.isEmpty()) {
                input.finishDraftComposition()
                break
            }
            input.handle(InputCommand.SelectCandidate(before.highlightedIndex.coerceIn(before.candidates.indices)))
            if (revision != editRevision) return false
            if (lengthLimitReached) break
            if (input.state.snapshot == before) {
                input.finishDraftComposition()
                break
            }
        }
        if (revision != editRevision) return false
        emit(input.state)
        if (revision != editRevision) return false
        resumePreparation()
        return revision == editRevision && submissionBlockReason == null
    }

    fun committedText(): String = text.toString()
    val hasNonBlankText: Boolean get() = text.isNotBlank()
    val length: Int get() = text.length
    fun committedUtf8Bytes(): Int? = exactUtf8ByteLength(text)

    fun replaceCommittedText(value: CharSequence): Boolean {
        val input = controller ?: return false
        if (value.length > maxChars || !withinByteBudget(value)) return false
        wipeText()
        val revision = editRevision
        text.append(value)
        caret = text.length
        return resetAfterInsertion(input, revision)
    }

    fun appendImported(value: String): Boolean {
        val input = controller ?: return false
        if (value.length > maxChars - text.length || !withinByteBudget(value, text)) return false
        val revision = ++editRevision
        insert(value, value.length)
        return resetAfterInsertion(input, revision)
    }

    private fun insert(value: String, cursorOffset: Int) {
        text.insert(caret, value)
        caret = UnicodeDeletionBoundary.caretAfterEdit(text, caret + cursorOffset)
    }

    private fun resetAfterInsertion(input: InputSessionController, revision: Long): Boolean {
        input.reset()
        if (revision != editRevision) return false
        resumePreparation()
        return revision == editRevision
    }

    /**
     * Re-enters an interrupted pre-edit as a composition instead of as text.
     *
     * Opening the AI panel hands over the raw pinyin of a composition that was
     * still open in the editor. Appending that reading as text leaves
     * unreadable letters in the draft; feeding it back as key events lets the
     * draft engine convert it exactly like fresh typing.  Converted text (a
     * selected segment) has no reading left to convert and stays literal.
     */
    fun appendPreedit(value: String): Boolean {
        val input = controller ?: return false
        if (!dev.zeroinput.ime.core.ChinesePreeditCode.accepts(value)) return appendImported(value)
        if (value.length > maxChars - text.length) return false
        val revision = ++editRevision
        var accepted = true
        try {
            for (key in value) {
                input.handle(InputCommand.Text(key.toString()))
                if (revision != editRevision || lengthLimitReached) {
                    accepted = false
                    break
                }
            }
        } catch (_: Exception) {
            accepted = false
        } finally {
            if (revision == editRevision) {
                try {
                    emit(input.state)
                } catch (_: Exception) {
                    accepted = false
                }
                finally { if (revision == editRevision) resumePreparation() }
            }
        }
        return accepted && revision == editRevision && !lengthLimitReached
    }

    /** Committed text only; the unfinished code is a separate pre-edit. */
    private fun emit(state: InputSessionState) {
        val preedit = preeditOf(state)
        val committed = if (!emitCommittedText) "" else if (maskCommitted && !showFullPrivateDraft) maskedPrivateDraft(text) else text.toString()
        hiddenPrefix = if (maskCommitted && !showFullPrivateDraft) text.length else 0
        displayedPrefix = hiddenPrefix.coerceAtMost(32)
        val revision = ++caretRevision
        renderCaret(dev.zeroinput.ime.ui.DraftCaretUi(
            if (caret < hiddenPrefix) -1 else displayedPrefix + caret - hiddenPrefix, revision))
        if (revision == caretRevision) render(committed, preedit, state)
    }

    private fun preeditOf(state: InputSessionState): String =
        // Not EngineSnapshot.composition: Rime formats a multi-syllable
        // pre-edit as "ni hao", which reads as committed words inside the
        // draft. The typed code is what the user is still entering.
        if (state.snapshot.isComposing) state.snapshot.rawInput else ""

    private fun prepare() {
        val state = controller?.state ?: return
        retryWhenIdle = false
        if (state.language != InputLanguage.CHINESE) {
            val previous = pendingWarmup
            warmup?.cancel()
            pendingWarmup = null
            if (previous != null) delivery?.discardThrough(previous.first)
            return
        }
        if (state.engineDescriptor?.isFallback != true) return
        // A retry must also re-attempt native runtime initialization; without
        // it an unavailable engine can never come back during this session.
        val request = EngineWarmupRequest(generation, state.language, null, null, state.privacy,
            chineseOptions = chineseOptions,
            retryInitialization = idleRetries > 0)
        if (pendingWarmup?.second == request && !lostPreparation()) return
        val coordinator = warmup ?: return
        graph().requestNativeWarmup(request)
        val ticket = coordinator.request(request)
        if (coordinator === warmup) pendingWarmup = ticket?.let { it to request }
    }

    private fun handleWarmupResult(input: InputSessionController, result: EngineWarmupResult) {
        when (result) {
            // A rejected or failed preparation used to be dropped, leaving the
            // draft on the small built-in table for the rest of the session.
            is EngineWarmupResult.Unavailable -> schedulePrepareRetry()
            is EngineWarmupResult.Prepared -> {
                // The controller can restore plain fallback pinyin without
                // committing it. An idle-only delivery gate discards the
                // prepared engine forever when the user starts typing before
                // the worker finishes.
                val adopted = input.adoptPreparedEngine(result.engine)
                if (controller !== input) return
                if (adopted) idleRetries = 0
                else if (input.state.engineDescriptor?.isFallback == true) schedulePrepareRetry()
            }
        }
    }

    /** Keeps a runtime that stays unavailable from retrying on every idle key. */
    private fun schedulePrepareRetry() {
        if (idleRetries >= MAX_PREPARE_RETRIES) return
        idleRetries++
        retryWhenIdle = true
    }

    private fun lostPreparation(): Boolean {
        val ticket = pendingWarmup?.first ?: return false
        return warmup?.endedWithoutDelivery(ticket, delivery ?: return false) == true
    }

    private fun resumePreparation() {
        delivery?.resume()
        if (lostPreparation()) {
            pendingWarmup = null
            schedulePrepareRetry()
        }
        if (retryWhenIdle && controller?.state?.snapshot?.isComposing == false) prepare()
    }

    override fun close() {
        retireSession()
    }

    private fun retireSession(): Long {
        val retired = ++generation
        // Removing a queued result or rendering the empty draft can start another session.
        // Detach all old owners before calling out so cleanup cannot reach their replacements.
        val input = controller
        val observer = runtimeObserver
        val coordinator = warmup
        val handoff = delivery
        controller = null
        runtimeObserver = null
        warmup = null
        delivery = null
        pendingWarmup = null
        showFullPrivateDraft = false
        retryWhenIdle = false
        idleRetries = 0
        wipeText()
        observer?.close()
        coordinator?.close()
        handoff?.close()
        input?.close()
        if (input != null && generation == retired) emit(input.state)
        return retired
    }

    private inner class DraftConnection : EditorConnection {
        // The draft has no editor-owned composing span; the pre-edit is
        // published from the engine snapshot instead.
        override fun setComposingText(text: String) = Unit
        override fun finishComposingText() = Unit
        override fun commitText(text: String): Boolean = commit(text, text.length)
        override fun commitPairedText(text: String, cursorOffset: Int): Boolean {
            if (cursorOffset !in 0..text.length) return false
            return commit(text, cursorOffset)
        }
        private fun commit(value: String, cursorOffset: Int): Boolean {
            pendingLimit = when {
                value.length > maxChars - text.length -> LengthLimit.CHARACTERS
                !withinByteBudget(value, text) -> LengthLimit.UTF8_BYTES
                else -> null
            }
            if (pendingLimit != null) {
                onLengthLimit()
                return false
            }
            insert(value, cursorOffset)
            return true
        }
        override fun deleteBeforeCursor() {
            if (caret > 0) {
                // Unlike an external editor, this buffer is already bounded by maxChars.
                // Truncating it can split a surrogate/grapheme or lose flag-pair parity.
                val end = caret - UnicodeDeletionBoundary.precedingLength(CharBuffer.wrap(text, 0, caret))
                val removed = caret - end
                val newLength = text.length - removed
                for (index in end until newLength) text.setCharAt(index, text[index + removed])
                for (index in newLength until text.length) text.setCharAt(index, '\u0000')
                text.setLength(newLength)
                caret = UnicodeDeletionBoundary.caretAfterEdit(text, end)
            }
            // Backspace at offset zero can still dismiss a failed insertion.
            pendingLimit = null
        }
        override fun performEditorAction(actionId: Int): Boolean = false
        override fun sendEnterKey() {
            // Idle Enter has no commit result in the controller snapshot.
            if (multiline && !commitText("\n")) retainRejectedDirectInput()
        }
    }

    private fun wipeText() {
        editRevision++
        for (index in 0 until text.length) text.setCharAt(index, '\u0000')
        text.setLength(0)
        caret = 0
        pendingLimit = null
        rejectedDirectLimit = null
        caretRevision++
    }

    private fun withinByteBudget(value: CharSequence, existing: CharSequence = ""): Boolean {
        val maximum = maxUtf8Bytes ?: return true
        val added = exactUtf8ByteLength(value) ?: return false
        val previous = exactUtf8ByteLength(existing) ?: return false
        return added <= maximum - previous
    }

    private companion object {
        /** Recovery attempts per session before the draft accepts the fallback. */
        const val MAX_PREPARE_RETRIES = 3
    }

    private object NoPersonalization : PersonalizationStore {
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
        override fun recordUse(id: String, learningAllowed: Boolean) = Unit
    }
}

internal fun maskedPrivateDraft(text: CharSequence): String {
    return "•".repeat(text.length.coerceAtMost(32))
}
