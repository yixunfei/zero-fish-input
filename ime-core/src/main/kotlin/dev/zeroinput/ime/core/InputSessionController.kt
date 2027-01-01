package dev.zeroinput.ime.core

import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.CandidateKind
import dev.zeroinput.engine.api.CandidateTextNormalizer
import dev.zeroinput.engine.api.EditorContext
import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.engine.api.EngineUpdate
import dev.zeroinput.engine.api.InputEngine
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.NextWordPredictor
import dev.zeroinput.engine.api.PersonalFrequencyStore
import dev.zeroinput.engine.api.PersonalizationStore
import dev.zeroinput.engine.api.ReadingSelectionEngine
import dev.zeroinput.engine.api.SymbolCodeEngine
import dev.zeroinput.engine.api.EngineDescriptor
import dev.zeroinput.engine.api.CompositionEditingEngine
import dev.zeroinput.engine.api.CompositionCursorEngine
import dev.zeroinput.ime.core.privacy.EditorPrivacyPolicy
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import dev.zeroinput.ime.core.privacy.SessionPrivacy

class InputSessionController(
    private val connection: EditorConnection,
    private val engineProvider: (InputLanguage) -> InputEngine,
    private val personalization: PersonalizationStore,
    private val privacyPolicy: EditorPrivacyPolicy = EditorPrivacyPolicy(),
    private val onStateChanged: (InputSessionState) -> Unit = {},
    private val languagePackProvider: (String) -> InputEngine? = { null },
    private val languagePackDiscoveryComplete: () -> Boolean = { true },
    /**
     * When true, [engineProvider] is expected to return a lightweight
     * fallback.  Native and language-pack engines are installed later through
     * [adoptPreparedEngine], so session creation never performs heavy work on
     * the IME input thread.
     */
    private val deferHeavyEngineCreation: Boolean = false,
    nextWordPredictor: NextWordPredictor = NextWordPredictor.Empty,
    private val wordAssociationsEnabled: () -> Boolean = { true },
    private val kaomojiCandidates: KaomojiCandidateSource = KaomojiCandidateSource.Empty,
    private val onAssociationWarmup: () -> Unit = {},
    private val personalPromotionThreshold: () -> Int = { 1 },
    private val learnFromCommittedText: () -> Boolean = { false },
) : AutoCloseable {
    private var engine: InputEngine? = null
    private var language = InputLanguage.CHINESE
    private var languagePackKey: String? = null
    private var editorInfo = EditorInfo()
    private var privacy = SessionPrivacy(
        isSensitive = false,
        suggestionsAllowed = true,
        learningAllowed = false,
        reason = dev.zeroinput.ime.core.privacy.PrivacyReason.USER_DISABLED,
    )
    // The configuration that produced [privacy].  evaluate() is deterministic
    // in editorInfo and configuration, and editorInfo only changes through
    // start(), which resets this marker; so an equal configuration cannot
    // produce a different session policy.
    private var evaluatedFor: PrivacyConfiguration? = null
    // Editor calls can synchronously start a new session or dispatch another edit.
    // Candidate-only refreshes do not supersede an in-flight editor operation.
    private var editRevision = 0L
    private var dispatchingRevision = -1L
    private val editorCallInFlight: Boolean get() = dispatchingRevision == editRevision

    private var routes: List<CandidateRoute?> = emptyList()
    /** Engine-owned state without personal candidates for controlled republishing. */
    private var rawEngineSnapshot = EngineSnapshot.Empty
    private var pendingCommit: PendingEngineCommit? = null
    private val recentComposition = RecentComposition()
    private val candidateWindow = CandidateWindow()
    private val personalPaging = PersonalCandidatePaging()
    private val associations = WordAssociationSession(nextWordPredictor, personalPromotionThreshold) { language, words ->
        // The privacy policy is re-evaluated at query time so a tightening
        // takes effect on the very next commit, matching the strip's own gate.
        if (privacy.personalizationAllowed) {
            (personalization as? PersonalFrequencyStore)?.frequenciesFor(words, language).orEmpty()
        } else {
            emptyMap()
        }
    }

    var state = InputSessionState()
        private set

    /**
     * Degradation counter for personalization writes.  A failing store must
     * never break the input path, so learning exceptions are deliberately
     * swallowed; this count keeps them observable for diagnostics and tests
     * without logging any user content.
     */
    var learningFailureCount = 0
        private set

    fun start(
        editorInfo: EditorInfo,
        initialLanguage: InputLanguage,
        privacyConfiguration: PrivacyConfiguration,
        languagePackKey: String? = null,
    ) {
        // A controller is normally created for one editor session, but making
        // start idempotent keeps a reused instance from leaking a native
        // engine or leaving a composing span owned by the previous editor.
        editRevision++
        val cleanup = preeditCleanup()
        closeEngine()
        if (evaluatedFor != null) duringEdit { releaseEditor(cleanup) } ?: return
        this.editorInfo = editorInfo
        privacy = privacyPolicy.evaluate(editorInfo, privacyConfiguration)
        evaluatedFor = privacyConfiguration
        language = initialLanguage
        this.languagePackKey = languagePackKey
        replaceEngine()
    }

    /**
     * Re-evaluates the active editor when a global privacy setting changes.
     *
     * A session must not continue using an older, more permissive policy after
     * the user enables incognito mode or disables learning.  Clearing the
     * pre-edit is deliberate: committing it could disclose text that the new
     * policy is meant to protect.
     *
     * @return true when the engine/session state was recreated.
     */
    fun updatePrivacy(configuration: PrivacyConfiguration): Boolean {
        // A repeated configuration cannot change the outcome: evaluate() is
        // deterministic and editorInfo only changes through start(), which
        // clears this marker.  Skipping the allocation keeps the tightening
        // semantics intact because a genuine change always compares unequal.
        if (evaluatedFor == null || configuration == evaluatedFor) return false
        val updated = privacyPolicy.evaluate(editorInfo, configuration)
        evaluatedFor = configuration
        if (updated == privacy) return false
        editRevision++
        privacy = updated
        val cleanup = preeditCleanup()
        recoverableEngine { engine?.reset() }
            .onFailure { closeEngine() }
        duringEdit { releaseEditor(cleanup) } ?: return true
        replaceEngine()
        return true
    }

    fun handle(command: InputCommand) {
        if (evaluatedFor == null || editorCallInFlight || pendingCommit?.retrying == true) return
        if (command is InputCommand.SelectComposition &&
            (command.expectedInput != state.snapshot.rawInput ||
                command.selection == state.snapshot.selection ||
                !command.selection.isValidFor(command.expectedInput))) return
        if (command is InputCommand.SelectCandidate) {
            val candidate = state.snapshot.candidates.getOrNull(command.visibleIndex)
            if (command.candidateId != null && candidate?.id != command.candidateId) return
            if (command.candidateId == null && candidate?.kind == CandidateKind.NEXT_WORD) return
        }
        if (command == InputCommand.InsertPinyinSeparator && !canInsertPinyinSeparator()) return
        editRevision++
        if (handlePendingCommit(command)) return
        if (!associationsAllowed()) invalidateWordAssociations()
        when (command) {
            is InputCommand.Text -> associations.hide()
            is InputCommand.SelectCandidate, is InputCommand.ChangeCandidatePage -> Unit
            InputCommand.Space -> if (!state.snapshot.isComposing) associations.clear()
            else -> associations.clear()
        }
        if (command != InputCommand.ReconvertLast) invalidateReconversion(publishState = false)
        if (privacy.isSensitive) {
            handleSensitive(command)
            return
        }
        val activeEngine = engine
        if (activeEngine == null) {
            // An optional/native engine can become unavailable while a
            // session is open. Never drop user input just because the
            // suggestion layer is unavailable; route basic editing directly
            // to the editor until the next session can recreate the engine.
            handleEditorFallback(command)
            return
        }
        try {
            when (command) {
                is InputCommand.Text -> handleText(activeEngine, command.value, literal = false, capsLock = command.capsLock)
                is InputCommand.LiteralText -> handleText(activeEngine, command.value, literal = true,
                    mayExtendPinyin = command.mayExtendPinyin)
                is InputCommand.PairedText -> commitPaired(activeEngine, command.opening, command.closing)
                InputCommand.Backspace -> handleKey(activeEngine, EngineKey.Backspace)
                InputCommand.Space -> handleSpace(activeEngine)
                InputCommand.Enter -> handleEnter(activeEngine, allowLearning = implicitLearningAllowed())
                InputCommand.ReconvertLast -> reconvert(activeEngine)
                InputCommand.UndoSelection -> (activeEngine as? CompositionEditingEngine)?.let {
                    apply(engineOperation { it.undoSelection() }, allowLearning = false)
                }
                InputCommand.InsertPinyinSeparator -> {
                    val key = EngineKey.Character("'")
                    if (!tryCursorEdit(activeEngine, key, allowLearning = false)) {
                        apply(engineOperation { activeEngine.handle(key) }, allowLearning = false)
                    }
                }
                InputCommand.SelectSyllable -> (activeEngine as? CompositionEditingEngine)?.let {
                    apply(engineOperation { it.selectSyllable() }, allowLearning = false)
                }
                is InputCommand.SelectComposition -> (activeEngine as? CompositionCursorEngine)?.let {
                    personalPaging.clear()
                    apply(engineOperation { it.selectComposition(command.selection) }, allowLearning = false)
                }
                is InputCommand.SelectCandidate -> {
                    if (command.candidateId == null ||
                        state.snapshot.candidates.getOrNull(command.visibleIndex)?.id == command.candidateId) {
                        selectCandidate(activeEngine, command.visibleIndex, learn = true)
                    }
                }
                is InputCommand.ChangeCandidatePage -> {
                    if (!rawEngineSnapshot.isComposing) return
                    if (personalPaging.changePage(command.direction, candidateWindow.snapshot(rawEngineSnapshot))) {
                        publish(rawEngineSnapshot)
                    } else {
                        val update = engineOperation { candidateWindow.changePage(activeEngine, rawEngineSnapshot, command.direction) }
                        apply(update, browsing = true)
                    }
                }
                is InputCommand.SelectReading -> (activeEngine as? ReadingSelectionEngine)?.let {
                    apply(engineOperation { it.selectReading(command.index) }, allowLearning = false)
                }
            }
        } catch (_: EngineOperationFailure) {
            // Native engines are optional and can fail after a session has
            // already started (for example when a JNI call loses its native
            // context).  Basic editing must remain usable in that case.
            if (recoverFromEngineFailure(activeEngine)) handleEditorFallback(command)
        }
    }

    fun switchLanguage() {
        setLanguage(if (language == InputLanguage.CHINESE) InputLanguage.ENGLISH else InputLanguage.CHINESE)
    }

    fun setLanguage(target: InputLanguage, packKey: String? = null) {
        if (language == target && languagePackKey == packKey) return
        if (evaluatedFor == null || editorCallInFlight || pendingCommit != null) return
        editRevision++
        if (state.snapshot.isComposing) {
            // Explicit switching preserves the user's unfinished input without learning.
            // commitText replaces the composing span; a rejected commit keeps this session.
            val raw = fallbackComposition(state.snapshot)
            if (raw.isNotEmpty() && !commitRawComposition(raw)) return
        }
        language = target
        languagePackKey = packKey
        duringEdit { releaseEditor(PreeditCleanup.NONE) } ?: return
        replaceEngine()
    }

    /** An action from the recovery UI may only affect the displayed pending edit. */
    fun recoverPendingCommit(expected: InputSessionState, action: CommitRecoveryAction) {
        val pending = pendingCommit ?: return
        if (state !== expected || pending.retrying || editorCallInFlight) return
        when (action) {
            CommitRecoveryAction.RETRY -> if (pending.result == CommitTextResult.REJECTED) {
                if (pending.wholeCompositionClear) {
                    pendingCommit = pending.copy(retrying = true)
                    clearActiveComposition(forTransfer = false)
                } else if (pending.clearingComposition) {
                    editRevision++
                    pendingCommit = pending.copy(retrying = true)
                    apply(pending.update)
                } else handle(InputCommand.SelectCandidate(0, pending.retryId))
            }
            CommitRecoveryAction.DISMISS -> reset()
        }
    }

    /** Append a local transcript only after the host has revalidated the released hold. */
    fun commitLocalDictation(transcript: String): CommitTextResult {
        val editor = connection as? PanelEditorConnection ?: return CommitTextResult.REJECTED
        val configuration = evaluatedFor ?: return CommitTextResult.REJECTED
        if (editorCallInFlight || pendingCommit != null || !privacyPolicy.allowsLocalDictation(editorInfo, configuration) ||
            transcript.length > 4096 || transcript.isBlank()) return CommitTextResult.REJECTED
        val before = state.snapshot
        val prefix = if (before.isComposing) fallbackComposition(before) else ""
        val revision = ++editRevision
        // Android replaces our composing span in this one edit. Clearing it first
        // would lose the user's typing even on an explicit rejection.
        val result = dispatchEditorCall { editor.commitPanelTextResult(prefix + transcript) }
        if (revision == editRevision && result != CommitTextResult.REJECTED) {
            // A candidate refresh can replace state during dispatch without starting a new edit.
            // Retire the prefix without touching the editor, even when its reply was lost.
            reset(PreeditCleanup.NONE)
        }
        return result
    }

    fun reset() = reset(preeditCleanup())

    /** A held Backspace is an editor operation. Lifecycle resets always retire the local composition. */
    fun clearCompositionByUser() {
        if (evaluatedFor == null || editorCallInFlight || pendingCommit?.retrying == true || !state.snapshot.isComposing) return
        if (preeditCleanup() == PreeditCleanup.CLEAR) clearActiveComposition(forTransfer = false)
        else reset()
    }

    private fun reset(cleanup: PreeditCleanup) {
        if (evaluatedFor == null) return
        editRevision++
        pendingCommit = null
        associations.clear()
        candidateWindow.clear()
        invalidateReconversion(publishState = false)
        recoverableEngine { engine?.reset() }
            .onFailure { closeEngine() }
        duringEdit { releaseEditor(cleanup) } ?: return
        publish(EngineSnapshot.Empty)
    }

    private enum class PreeditCleanup { NONE, FINISH, CLEAR }

    private fun preeditCleanup(): PreeditCleanup {
        // Recovery UI can display a failed commit even if the editor never had a composing span.
        val pending = pendingCommit
        val before = pending?.before ?: state.snapshot
        return when {
            before.composition.isEmpty() -> PreeditCleanup.NONE
            pending?.clearingComposition == true || pending?.result == CommitTextResult.UNKNOWN -> PreeditCleanup.FINISH
            else -> PreeditCleanup.CLEAR
        }
    }

    /** Null means the callback superseded this edit, regardless of the editor's return value. */
    private inline fun <T : Any> whileCurrent(action: () -> T): T? {
        val revision = editRevision
        val result = action()
        return result.takeIf { revision == editRevision }
    }

    private inline fun <T : Any> duringEdit(action: () -> T): T? =
        whileCurrent { dispatchEditorCall(action) }

    // During a platform call the visible preedit may lag behind the engine.
    // Only the calling revision is busy. A synchronous restart can accept new input.
    private inline fun <T> dispatchEditorCall(action: () -> T): T {
        val previous = dispatchingRevision
        dispatchingRevision = editRevision
        return try {
            action()
        } finally {
            dispatchingRevision = previous
        }
    }

    private fun releaseEditor(cleanup: PreeditCleanup) {
        // An empty replacement without a composing span deletes the editor's ordinary selection.
        if (connection is CommitConfirmingEditorConnection) {
            whileCurrent { connection.cancelPendingEditorWork() } ?: return
        }
        when (cleanup) {
            PreeditCleanup.NONE -> Unit
            PreeditCleanup.FINISH -> connection.finishComposingText()
            PreeditCleanup.CLEAR -> connection.clearComposingText()
        }
    }

    /** Transfers only this IME's unfinished preedit to a bounded local draft. */
    fun handoffComposition(maxChars: Int, receive: (String) -> Boolean): Boolean {
        if (evaluatedFor == null || editorCallInFlight || pendingCommit != null) return false
        if (privacy.isSensitive || !privacy.independentAiAllowed || maxChars < 1) return false
        val snapshot = state.snapshot
        if (!snapshot.isComposing) return true
        val value = fallbackComposition(snapshot)
        if (value.isEmpty() || value.length > maxChars || whileCurrent { receive(value) } != true) return false
        return clearActiveComposition(forTransfer = true)
    }

    private fun clearActiveComposition(forTransfer: Boolean): Boolean {
        val before = pendingCommit?.before ?: state.snapshot
        editRevision++
        val result = duringEdit { connection.clearComposingTextResult() } ?: return false
        // A refused transfer discards its staged draft. The original engine and editor span remain editable.
        if (forTransfer && result == CommitTextResult.REJECTED) return false
        associations.clear()
        if (result != CommitTextResult.ACCEPTED) {
            pendingCommit = PendingEngineCommit(EngineUpdate(EngineSnapshot.Empty), before, "", false, result, "",
                wholeCompositionClear = true)
            publishPendingCommit()
            return false
        }
        pendingCommit = null
        candidateWindow.clear()
        invalidateReconversion(publishState = false)
        recoverableEngine { engine?.reset() }.onFailure { closeEngine() }
        publish(EngineSnapshot.Empty)
        return true
    }

    /** Finish a draft without the explicit Enter action that discards selected segments. */
    fun finishDraftComposition() {
        val active = engine ?: return
        if (evaluatedFor == null || editorCallInFlight || pendingCommit != null || privacy.isSensitive) return
        val snapshot = state.snapshot
        if (!snapshot.isComposing || snapshot.canUndoSelection && snapshot.composition.isEmpty()) return
        editRevision++
        invalidateReconversion(publishState = false)
        flushUnconsumedComposition(active, snapshot)
    }

    /** An external cursor move hands the visible preedit back to the editor, without learning. */
    fun finishCompositionForCursorMove() {
        if (evaluatedFor == null || !state.snapshot.isComposing) return
        reset(if (preeditCleanup() == PreeditCleanup.NONE) PreeditCleanup.NONE else PreeditCleanup.FINISH)
    }

    /** Cursor, panel, settings and external-commit boundaries discard all prediction context. */
    fun invalidateWordAssociations() {
        val visible = showingAssociations
        associations.clear()
        if (visible) publish(rawEngineSnapshot, preserveModelRanking = true)
    }

    private val showingAssociations: Boolean
        get() = state.snapshot.candidates.firstOrNull()?.kind == CandidateKind.NEXT_WORD

    /** Only the expression suffix changes. Keep conversion order, paging and editor state intact. */
    fun refreshKaomojiCandidates() {
        val visible = state.snapshot
        if (pendingCommit != null || !privacy.personalizationAllowed || !visible.isComposing ||
            language != InputLanguage.CHINESE || languagePackKey != null || engine?.descriptor?.id != "rime.luna-pinyin") return
        val base = visible.candidates.dropLastWhile { it.id.startsWith("kaomoji:") }
        val updated = withKaomoji(visible.copy(candidates = base))
        if (updated == visible) return
        rebuildRoutes(updated)
        state = state.copy(snapshot = updated, candidateRevision = state.candidateRevision + 1)
        recoverable { onStateChanged(state) }
    }

    /** Refresh the active composition or the still-visible next-word choices. */
    fun refreshPersonalization() {
        if (pendingCommit != null) return
        if (engine == null || !canPersonalizeCandidates()) return
        if (!associationsAllowed()) {
            associations.clear()
        } else if (showingAssociations) {
            associations.refresh(language) { value ->
                (engine as? CandidateTextNormalizer)?.normalizeCandidateText(value) ?: value
            }
        }
        if (state.snapshot.isComposing || (showingAssociations && state.snapshot.candidates != associations.candidates)) {
            publish(rawEngineSnapshot, preserveModelRanking = true)
        }
    }

    /** A dictionary change can be published before its UI refresh reaches this thread. */
    private fun rejectRevokedPage(activeEngine: InputEngine, character: Char? = null): Boolean {
        if (language != InputLanguage.CHINESE || !personalPaging.filtersRevoked(personalization)) return false
        // A code extension still belongs to the composition and will publish its own fresh page.
        if (character != null && engineOperation { activeEngine.acceptsCompositionCharacter(character) }) return false
        personalPaging.clear()
        publish(rawEngineSnapshot)
        return true
    }

    private fun handleSpace(activeEngine: InputEngine) {
        if (rejectRevokedPage(activeEngine)) return
        val snapshot = state.snapshot
        if (personalPaging.editsPending ||
            (personalPaging.editsApplied && snapshot.isComposing && snapshot.candidates.isEmpty())) {
            // Preserve the key without selecting an unverified or removed dictionary row.
            commitUnconsumedKey(activeEngine, snapshot, snapshot, " ")
            return
        }
        val highlight = snapshot.highlightedIndex
        if (language == InputLanguage.CHINESE && snapshot.isComposing && snapshot.candidates.isNotEmpty() &&
            (personalPaging.editsApplied || state.modelRanked || hasReroutedHighlight())) {
            val accepted = selectCandidate(activeEngine, highlight, learn = implicitLearningAllowed())
            if (accepted && snapshot.spaceAddsSeparator && !state.snapshot.isComposing) {
                commitLiteral(activeEngine, " ")
            }
        } else {
            // English Space finishes the spelling, even when browsing a later page.
            handleKey(activeEngine, EngineKey.Space)
        }
    }

    private fun hasReroutedHighlight(): Boolean {
        if (candidateWindow.isBrowsing || personalPaging.isBrowsing) return true
        val route = routes.getOrNull(state.snapshot.highlightedIndex)
        if (route is CandidateRoute.Personal || route is CandidateRoute.Kaomoji) return true
        if (language != InputLanguage.CHINESE) return false
        return route is CandidateRoute.Engine &&
            !route.reference.matches(rawEngineSnapshot.candidates.getOrNull(rawEngineSnapshot.highlightedIndex))
    }

    /** Requests private frequency preparation only when this editor may use associations. */
    fun requestAssociationWarmup() {
        if (associationsAllowed()) onAssociationWarmup()
    }

    private fun associationsAllowed(): Boolean = evaluatedFor != null && wordAssociationsEnabled() && privacy.personalizationAllowed &&
        !privacy.isSensitive && EditorInputOptions.from(editorInfo).layout == EditorLayout.TEXT

    private fun commitPredictableText(text: String, onConfirmed: (() -> Unit)? = null): Boolean {
        val committed = commitWithLearning(text, onConfirmed) ?: return false
        if (!localCommitAccepted(text, committed)) return false
        if (associationsAllowed()) associations.committed(text, language) { value ->
            (engine as? CandidateTextNormalizer)?.normalizeCandidateText(value) ?: value
        }
        else associations.clear()
        return true
    }

    /** Main-thread-only handoff. A revision is consumed once and routes remain engine-owned. */
    fun applyModelWinner(revision: Long, candidateIndex: Int): Boolean {
        if (pendingCommit != null) return false
        if (revision != state.candidateRevision || candidateWindow.isBrowsing || personalPaging.isBrowsing || personalPaging.editsApplied) return false
        val candidate = modelCandidates().getOrNull(candidateIndex) ?: return false
        val promoted = ModelRankingPolicy.promote(state.snapshot, candidate.id) ?: return false
        rebuildRoutes(promoted)
        state = state.copy(snapshot = promoted, modelRanked = true, candidateRevision = state.candidateRevision + 1)
        recoverable { onStateChanged(state) }
        return true
    }

    fun modelCandidates(): List<Candidate> = if (pendingCommit != null || candidateWindow.isBrowsing || personalPaging.isBrowsing ||
        personalPaging.editsApplied || personalPaging.hasPersonalPriority) emptyList()
        else ModelRankingPolicy.eligible(state)

    fun clearModelRanking() {
        if (state.modelRanked) publish(rawEngineSnapshot)
    }

    fun invalidateReconversion(publishState: Boolean = true) {
        val changed = recentComposition.available
        recentComposition.clear()
        (connection as? ReconversionEditorConnection)?.invalidateReconversion()
        if (changed && publishState) publish(rawEngineSnapshot)
    }

    private fun canInsertPinyinSeparator(): Boolean {
        val snapshot = state.snapshot
        val selection = snapshot.selection ?: return false
        val raw = snapshot.rawInput
        return snapshot.canSelectSyllable && selection.isValidFor(raw) && selection.upper > 0 &&
            raw.getOrNull(selection.lower - 1) != '\'' && raw.getOrNull(selection.upper) != '\''
    }

    private fun reconvert(activeEngine: InputEngine) {
        val editing = activeEngine as? CompositionEditingEngine ?: return
        val editor = connection as? ReconversionEditorConnection ?: return
        if (state.snapshot.isComposing || !privacy.suggestionsAllowed) return
        recentComposition.consume { reading, text ->
            val restored = engineOperation { editing.restoreComposition(reading) }
            if (isRestoredComposition(restored, reading) &&
                (duringEdit { editor.reopenCommittedText(text) } ?: return@consume)) {
                apply(restored)
            } else {
                engineOperation { activeEngine.reset() }
                invalidateReconversion(publishState = false)
                publish(EngineSnapshot.Empty)
            }
        }
    }

    override fun close() {
        if (evaluatedFor == null) return
        editRevision++
        val cleanup = preeditCleanup()
        evaluatedFor = null
        closeEngine()
        routes = emptyList()
        duringEdit { releaseEditor(cleanup) } ?: return
        // The input view can outlive the editor connection. Publish an empty
        // snapshot so candidates from the previous application are never left
        // visible while the IME is idle or between sessions.
        publish(EngineSnapshot.Empty)
    }

    /**
     * Re-attempts selecting the configured language-pack engine.  The app
     * graph discovers packs asynchronously, so a session may initially have
     * fallen back to the built-in engine before discovery completed.  A
     * reload is only safe while there is no composing text; callers can retry
     * after the current composition is committed.
     */
    fun reloadEngineIfIdle(): Boolean {
        if (evaluatedFor == null || editorCallInFlight || state.snapshot.isComposing) return false
        editRevision++
        replaceEngine()
        return true
    }

    /** Backwards-compatible name for callers interested specifically in packs. */
    fun reloadLanguagePackIfIdle(): Boolean = reloadEngineIfIdle()

    /** Check before revoking editor work. The actual handoff rechecks this and the prepared context. */
    fun canAdoptPreparedEngine(): Boolean {
        if (evaluatedFor == null || editorCallInFlight || !privacy.suggestionsAllowed || pendingCommit != null) return false
        val snapshot = state.snapshot
        if (!snapshot.isComposing) return true
        // Selected segments, cursor edits and package engines carry state that raw pinyin cannot restore.
        val input = snapshot.rawInput
        return language == InputLanguage.CHINESE && languagePackKey == null &&
            state.engineDescriptor?.isFallback == true && engine is CompositionEditingEngine &&
            !snapshot.canUndoSelection && snapshot.selection?.isAtEnd(input) != false &&
            input.length in 1..MAX_PINYIN_LENGTH && ChinesePreeditCode.accepts(input)
    }

    /**
     * Installs an engine that was prepared for this exact editor context.
     * Sensitive/session changes reject the result and close it, preventing
     * stale native state from crossing an editor boundary. A small built-in
     * pinyin pre-edit may be restored into a prepared composition engine so
     * native startup never turns its first letter into literal editor text.
     * The caller retains no ownership after this method returns.
     */
    fun adoptPreparedEngine(prepared: PreparedInputEngine): Boolean {
        if (!canAdoptPreparedEngine() || !matches(prepared)) {
            prepared.close()
            return false
        }
        val previous = state.snapshot
        if (previous.isComposing) return adoptPreparedComposition(prepared, previous.rawInput)
        val candidate = prepared.takeEngine()
        if (candidate == null) return false
        closeEngine()
        routes = emptyList()
        engine = candidate
        languagePackKey = prepared.languagePackKey
        publish(prepared.snapshot)
        return true
    }

    private fun adoptPreparedComposition(prepared: PreparedInputEngine, input: String): Boolean {
        val candidate = prepared.takeEngine() ?: return false
        val restored = try {
            recoverableEngine { (candidate as? CompositionEditingEngine)?.restoreComposition(input) }.getOrNull()
        } catch (failure: Throwable) {
            closeSafely(candidate)
            throw failure
        }
        if (!isRestoredComposition(restored, input)) {
            closeSafely(candidate)
            return false
        }

        closeEngine()
        routes = emptyList()
        engine = candidate
        languagePackKey = prepared.languagePackKey
        apply(requireNotNull(restored))
        return true
    }

    // A restore must not submit an edit or transfer a different preedit into the editor.
    private fun isRestoredComposition(update: EngineUpdate?, input: String): Boolean {
        if (update == null || !update.consumed || update.committedText.isNotEmpty()) return false
        val snapshot = update.snapshot
        return snapshot.rawInput == input && snapshot.composition.isNotEmpty() &&
            !snapshot.canUndoSelection && snapshot.selection?.isAtEnd(input) != false
    }

    private fun replaceEngine() {
        closeEngine()
        routes = emptyList()
        if (!privacy.suggestionsAllowed) {
            // Sensitive editors do not need an engine at all. Avoid creating
            // native sessions or loading dictionaries for a field that has
            // explicitly opted out of suggestions.
            publish(EngineSnapshot.Empty)
            return
        }

        // The service uses a small in-memory fallback here.  The normal
        // provider path remains available for pure-core callers and tests;
        // Android integration installs expensive engines through the prepared
        // engine handoff above.
        if (deferHeavyEngineCreation) {
            installImmediateEngine()
            return
        }

        val requestedPackKey = languagePackKey
        val packEngine = requestedPackKey?.let { key ->
            recoverableEngine { languagePackProvider(key) }.getOrNull()
        }?.let { candidate ->
            val supportsLanguage = recoverableEngine {
                language in candidate.descriptor.languages
            }.getOrDefault(false)
            if (supportsLanguage) {
                candidate
            } else {
                closeSafely(candidate)
                null
            }
        }
        // A null pack engine can mean that asynchronous discovery has not
        // completed yet.  Keep the requested key so the app can retry it when
        // the registry publishes a refresh.  Once discovery is known to be
        // complete, an absent key is stale and is cleared so the session state
        // cannot advertise a package that is no longer installed.
        val discoveryComplete = recoverable { languagePackDiscoveryComplete() }.getOrDefault(true)
        if (requestedPackKey != null && packEngine == null && discoveryComplete) {
            languagePackKey = null
        }
        if (packEngine != null) {
            val snapshot = startEngine(packEngine)
            if (snapshot != null) {
                engine = packEngine
                publish(snapshot)
                return
            }
            closeSafely(packEngine)
            languagePackKey = null
        }

        val baseEngine = recoverableEngine { engineProvider(language) }.getOrNull()
        val snapshot = baseEngine?.let(::startEngine)
        if (snapshot != null) {
            engine = baseEngine
            publish(snapshot)
        } else {
            baseEngine?.let(::closeSafely)
            // No engine is a supported state.  Input commands will use the
            // direct editor path until a new session can create one.
            publish(EngineSnapshot.Empty)
        }
    }

    private fun installImmediateEngine() {
        val immediate = recoverableEngine { engineProvider(language) }.getOrNull()
        val snapshot = immediate?.let(::startEngine)
        if (snapshot != null) {
            engine = immediate
            publish(snapshot)
        } else {
            immediate?.let(::closeSafely)
            publish(EngineSnapshot.Empty)
        }
    }

    private fun matches(prepared: PreparedInputEngine): Boolean =
        privacy.suggestionsAllowed &&
            prepared.language == language &&
            prepared.languagePackKey == languagePackKey &&
            prepared.packageName == editorInfo.packageName &&
            prepared.privacy == privacy &&
            prepared.snapshot.isComposing.not() &&
            recoverableEngine { language in prepared.descriptor.languages }.getOrDefault(false)

    private companion object {
        const val MAX_PINYIN_LENGTH = 128
    }

    private fun canPersonalizeCandidates(): Boolean = !privacy.isSensitive &&
        (privacy.personalizationAllowed || language == InputLanguage.CHINESE && privacy.conversionPersonalizationAllowed)

    private fun implicitLearningAllowed(): Boolean = privacy.learningAllowed && learnFromCommittedText()

    /** An interior key belongs to the raw preedit. Never replay it at the editor's end cursor. */
    private fun tryCursorEdit(activeEngine: InputEngine, key: EngineKey, allowLearning: Boolean): Boolean {
        val before = state.snapshot
        val input = before.rawInput
        val selection = before.selection ?: return false
        if (selection.isAtEnd(input)) return false
        val character = when (key) {
            EngineKey.Backspace -> null
            is EngineKey.Character -> key.text.singleOrNull()?.lowercaseChar()
                ?.takeIf(ChinesePreeditCode::acceptsCharacter) ?: return false
            else -> return false
        }
        if (!selection.isValidFor(input)) return true
        val collapsed = selection.start == selection.end
        if (collapsed && character == null && selection.lower == 0) return true
        val canEdit = if (character == null) true else
            recoverableEngine { activeEngine.acceptsCompositionCharacter(character) }.getOrNull()
        if (canEdit == false) return false
        if (collapsed && character != null && input.length >= MAX_PINYIN_LENGTH) return true
        val update = if (canEdit == true) recoverableEngine { activeEngine.handle(key) }.getOrNull() else null
        if (update != null && (update.consumed || update.committedText.isNotEmpty())) {
            apply(update, input, allowLearning)
        } else {
            // Build the expected replacement only on the uncommon decline/failure path.
            val from = if (collapsed && character == null) selection.lower - 1 else selection.lower
            val edited = input.replaceRange(from, selection.upper, character?.toString().orEmpty())
            // Replacing a range with the same letter must also collapse the selection.
            if (update != null && compositionInput(update.snapshot) == edited &&
                (edited != input || update.snapshot.selection != selection)) {
                apply(update)
            } else {
                finishCursorEdit(activeEngine, edited, engineLost = update == null || update.snapshot.rawInput != input)
            }
        }
        return true
    }

    private fun finishCursorEdit(activeEngine: InputEngine, edited: String, engineLost: Boolean) {
        // A declined edit may still have discarded the engine's original input.
        // Do not leave its old candidates selectable if the editor rejects the replacement.
        if (engineLost) closeEngine()
        if (edited.isEmpty()) {
            reset()
            return
        }
        if (!commitRawComposition(edited, preeditLost = engineLost)) return
        if (!engineLost) resetAfterCommit(activeEngine)
        publish(EngineSnapshot.Empty)
    }

    private fun handleText(activeEngine: InputEngine, value: String, literal: Boolean,
        mayExtendPinyin: Boolean = false, capsLock: Boolean = false) {
        // The keyboard emits an apostrophe as a delimiter while composing. The selected
        // pack may still be loading, so only the actual engine can override that route.
        val asCode = if (activeEngine is SymbolCodeEngine && state.snapshot.isComposing &&
            value.length == 1 && (literal || value == "'")) {
            engineOperation { activeEngine.continuesCodeWithSymbol(value[0]) }
        } else if (mayExtendPinyin && state.snapshot.isComposing &&
            (language == InputLanguage.ENGLISH && value == "'" ||
                language == InputLanguage.CHINESE && activeEngine is CompositionEditingEngine && (value == "'" || value == ";"))) {
            engineOperation { activeEngine.acceptsCompositionCharacter(value[0]) }
        } else !literal
        if (asCode) handleKey(activeEngine, EngineKey.Character(value, capsLock))
        else commitLiteral(activeEngine, value)
    }

    private fun handleKey(
        activeEngine: InputEngine,
        key: EngineKey,
        allowLearning: Boolean = implicitLearningAllowed(),
    ) {
        if (tryCursorEdit(activeEngine, key, allowLearning)) return
        // Engines can commit their own highlight on punctuation, even when the old page had no edits.
        if (key is EngineKey.Character && state.snapshot.isComposing &&
            rejectRevokedPage(activeEngine, key.text.singleOrNull())) return
        // Resolve the displayed choice first, then let the engine format punctuation.
        // A fallback word must receive the same editor acknowledgement before punctuation on every page.
        val reroutedChinese = key is EngineKey.Character && language == InputLanguage.CHINESE &&
            state.snapshot.isComposing && state.snapshot.candidates.isNotEmpty() &&
            (hasReroutedHighlight() || state.engineDescriptor?.isFallback == true &&
                key.text.singleOrNull()?.let { !it.isLetterOrDigit() && !it.isWhitespace() } == true)
        if ((state.modelRanked || personalPaging.editsApplied || personalPaging.editsPending || reroutedChinese) &&
            key is EngineKey.Character &&
            (key.text.singleOrNull()?.let { !engineOperation { activeEngine.acceptsCompositionCharacter(it) } }
                ?: (key.text.isNotEmpty() && reroutedChinese))) {
            if (state.snapshot.candidates.isNotEmpty()) {
                if (!selectCandidate(activeEngine, state.snapshot.highlightedIndex, learn = allowLearning, beforeSymbol = true)) return
            } else if (!flushUnconsumedComposition(activeEngine, state.snapshot)) return
            if (engine !== activeEngine) {
                if (engine == null) handleEditorFallback(InputCommand.Text(key.text))
                return
            }
        }
        // The published state is authoritative for the key's starting
        // point. Adapter properties may lag behind the EngineUpdate that was
        // already rendered to the user.
        val before = state.snapshot
        val learningShortcut = before.rawInput.ifBlank { before.composition }
        val update = engineOperation { activeEngine.handle(key) }
        if (update.consumed || update.committedText.isNotEmpty()) {
            apply(update, learningShortcut, allowLearning)
            return
        }

        if (key == EngineKey.Backspace) {
            if (reflectsBackspace(before, update.snapshot)) {
                apply(update, learningShortcut, allowLearning)
                return
            }
            // Do not leave an unconsumed pre-edit span attached to the
            // editor.  Commit the raw composition first, then route the
            // backspace to the editor just like any other unconsumed key.
            if (!flushUnconsumedComposition(activeEngine, update.snapshot, before)) return
            duringEdit { connection.deleteBeforeCursor() } ?: return
            publish(rawEngineSnapshot)
            return
        }

        val fallbackText = when (key) {
            is EngineKey.Character -> key.text
            EngineKey.Space -> " "
            else -> null
        } ?: return
        if (key is EngineKey.Character && reflectsCharacter(before, update.snapshot, key.text)) {
            apply(update, learningShortcut, allowLearning)
            return
        }
        // An unconsumed update can already have cleared the engine snapshot.
        // Publishing it before flushing would erase the editor preedit even
        // when the editor subsequently rejects the raw replacement.
        commitUnconsumedKey(activeEngine, update.snapshot, before, fallbackText)
    }

    private fun apply(
        update: EngineUpdate,
        learningShortcut: String = "",
        allowLearning: Boolean = false,
        browsing: Boolean = false,
        allowReconversion: Boolean = true,
    ) {
        // A compound key may need the current page to select its visible highlight first.
        // Retire page routes only when the engine advances beyond browsing.
        if (!browsing) candidateWindow.clear()
        if (update.committedText.isNotEmpty()) {
            val reading = update.committedInput.ifBlank { learningShortcut }
            // commitText replaces the active composing span.  Finishing first
            // would make the pre-edit (for example, "ni") permanent and then
            // append the selected candidate (for example, "你").
            val learn = if (allowLearning && canPersonalizeCandidates() && update.learnable) {
                val value = update.learningText ?: update.committedText.trimEnd(' ')
                if (value.isEmpty()) null else learnOnConfirmation {
                    personalization.prepareLearning(update.learningInput.ifBlank { reading.ifBlank { value } }, value, language)
                }
            } else null
            // Recovery text may be visible even when the editor never had a composing span.
            val before = pendingCommit?.before ?: state.snapshot
            val result = commitWithLearning(update.committedText, learn) ?: return
            if (result != CommitTextResult.ACCEPTED) {
                associations.clear()
                pendingCommit = PendingEngineCommit(update, before, learningShortcut, allowLearning, result,
                    "commit:retry:${state.candidateRevision + 1}")
                publishPendingCommit()
                return
            }
            pendingCommit = null
            if (associationsAllowed()) associations.committed(update.committedText, language) { value ->
                (engine as? CandidateTextNormalizer)?.normalizeCandidateText(value) ?: value
            } else associations.clear()
            if (allowReconversion && language == InputLanguage.CHINESE && engine is CompositionEditingEngine &&
                connection is ReconversionEditorConnection && !update.snapshot.isComposing) {
                // A local and a native candidate with the same text share the native route.
                // Its canonical learning reading may not be a valid code in this layout.
                recentComposition.remember(before.rawInput.ifBlank { reading }, update.committedText)
            }
        }
        if (update.snapshot.composition.isNotEmpty()) {
            if (update.committedText.isNotEmpty() || update.snapshot.composition != state.snapshot.composition) {
                duringEdit { connection.setComposingText(update.snapshot.composition) } ?: return
            }
        } else if (update.committedText.isEmpty() && state.snapshot.composition.isNotEmpty()) {
            // A commit already replaces Android's composing span. Paging and idle
            // keys need no extra binder calls to rewrite or clear that span.
            val before = pendingCommit?.before ?: state.snapshot
            val result = duringEdit { connection.clearComposingTextResult() } ?: return
            if (result != CommitTextResult.ACCEPTED) {
                associations.clear()
                pendingCommit = PendingEngineCommit(update, before, "", false, result, "")
                publishPendingCommit()
                return
            }
            pendingCommit = null
        }
        val unchangedPage = browsing && !update.consumed && update.committedText.isEmpty() &&
            update.snapshot.candidates == rawEngineSnapshot.candidates
        publish(update.snapshot, preserveModelRanking = unchangedPage)
    }

    private fun learnOnConfirmation(prepare: () -> (() -> Unit)): (() -> Unit)? {
        val write = recoverable(prepare).onFailure { learningFailureCount++ }.getOrNull() ?: return null
        val revision = editRevision
        return { if (revision == editRevision) recoverable(write).onFailure { learningFailureCount++ } }
    }

    private fun commitWithLearning(text: String, onConfirmed: (() -> Unit)?): CommitTextResult? = duringEdit {
        if (onConfirmed != null && connection is CommitConfirmingEditorConnection) {
            connection.commitTextWithConfirmation(text, onConfirmed)
        } else {
            connection.commitTextResult(text).also { if (it == CommitTextResult.ACCEPTED) onConfirmed?.invoke() }
        }
    }

    private fun localCommitAccepted(text: String, result: CommitTextResult, preeditLost: Boolean = false): Boolean {
        when {
            result == CommitTextResult.ACCEPTED -> return true
            result == CommitTextResult.UNKNOWN || preeditLost -> {
                associations.clear()
                pendingCommit = PendingEngineCommit(EngineUpdate(EngineSnapshot.Empty, committedText = text),
                    state.snapshot, "", false, result, "commit:retry:${state.candidateRevision + 1}")
                publishPendingCommit()
            }
            else -> {
                // A definite rejection leaves the original composition and candidate routes editable.
                state = state.copy(directCommitFailure = result)
                recoverable { onStateChanged(state) }
            }
        }
        return false
    }

    private fun handleEnter(activeEngine: InputEngine, allowLearning: Boolean): Boolean {
        // The controller's published snapshot is the view shown to the user
        // and remains authoritative even when an adapter updates its mutable
        // property lazily.  Fall back to the adapter only for engines that
        // have not published a composing state yet.
        val before = state.snapshot
        if (!before.isComposing) {
            duringEdit { performEnterAction() } ?: return false
            publish(EngineSnapshot.Empty)
            return true
        }

        val rawComposition = before.rawInput.ifBlank { before.composition }
        // Keep both engine state and the editor's composing span until the
        // editor accepts the replacement, so a rejected Enter can be retried.
        val learn = if (allowLearning && privacy.learningAllowed && privacy.personalizationAllowed &&
            (language == InputLanguage.ENGLISH || rawComposition.codePoints().allMatch(Character::isIdeographic))) {
            learnOnConfirmation {
                personalization.prepareLearning(before.rawInput.ifBlank { rawComposition }, rawComposition, language)
            }
        } else null
        if (!commitRawComposition(rawComposition, learn)) return false
        resetAfterCommit(activeEngine)
        publish(EngineSnapshot.Empty)
        return true
    }

    private fun resetAfterCommit(activeEngine: InputEngine) {
        recoverableEngine { activeEngine.reset() }
            .onFailure { if (engine === activeEngine) closeEngine() }
    }

    private fun prepareSymbol(activeEngine: InputEngine): Boolean {
        val before = state.snapshot
        if (!before.isComposing) return true
        if (before.candidates.isNotEmpty() &&
            !selectCandidate(activeEngine, before.highlightedIndex, learn = implicitLearningAllowed(), beforeSymbol = true)) {
            return false
        }
        return flushUnconsumedComposition(activeEngine, state.snapshot)
    }

    private fun commitLiteral(activeEngine: InputEngine, text: String) {
        if (text.isEmpty() || !prepareSymbol(activeEngine)) return
        val result = duringEdit { connection.commitTextResult(text) } ?: return
        associations.clear()
        publish(rawEngineSnapshot, directResult = result)
    }

    private fun commitPaired(activeEngine: InputEngine, opening: String, closing: String) {
        if (opening.isEmpty() || closing.isEmpty() || !prepareSymbol(activeEngine)) return
        val result = duringEdit { connection.commitPairedTextResult(opening + closing, opening.length) } ?: return
        associations.clear()
        publish(rawEngineSnapshot, directResult = result)
    }

    private fun performEnterAction() {
        val action = editorInfo.imeOptions and EditorInfo.IME_MASK_ACTION
        if (EditorInputOptions.enterAction(editorInfo) == EnterAction.NEW_LINE ||
            whileCurrent { connection.performEditorActionResult(action) } == CommitTextResult.REJECTED) {
            connection.sendEnterKey()
        }
    }

    /** False stops a compound key before it can submit a second edit. */
    private fun selectCandidate(
        activeEngine: InputEngine,
        visibleIndex: Int,
        learn: Boolean,
        beforeSymbol: Boolean = false,
    ): Boolean {
        val revision = editRevision
        when (val route = routes.getOrNull(visibleIndex)) {
            CandidateRoute.EnglishSpelling -> {
                // The original engine page was evicted. Never select its former index on another page.
                if (beforeSymbol) {
                    if (!handleEnter(activeEngine, allowLearning = learn)) return false
                } else handleKey(activeEngine, EngineKey.Space, allowLearning = learn)
            }
            is CandidateRoute.Engine -> {
                if (rejectRevokedPage(activeEngine)) return false
                // Use the last published state rather than the adapter's
                // mutable property; native adapters may expose a stale
                // snapshot between callbacks.
                val learningShortcut = state.snapshot.rawInput
                val update = engineOperation {
                    candidateWindow.select(activeEngine, route.reference, rawEngineSnapshot, beforeSymbol)
                }
                // A following literal or pair takes over the editor range even on an uncertain dispatch.
                apply(update, learningShortcut, learn, browsing = candidateWindow.isBrowsing, allowReconversion = !beforeSymbol)
                if (!update.consumed && update.committedText.isEmpty()) return false
            }
            is CandidateRoute.Personal -> {
                // The selection ID owns learning. Reopening needs the actual keys, including separators.
                val rawInput = state.snapshot.rawInput
                val record = if (learn && canPersonalizeCandidates()) {
                    learnOnConfirmation { personalization.prepareUsageRecord(route.id) }
                } else null
                if (!personalPaging.canSelect(personalization)) {
                    personalPaging.clear()
                    publish(rawEngineSnapshot)
                    return false
                }
                if (!commitLocalCandidate(activeEngine, route.text, record)) return false
                if (!beforeSymbol && language == InputLanguage.CHINESE && activeEngine is CompositionEditingEngine &&
                    connection is ReconversionEditorConnection) recentComposition.remember(rawInput, route.text)
                publish(EngineSnapshot.Empty)
            }
            is CandidateRoute.Association -> {
                if (!associationsAllowed() || rawEngineSnapshot.isComposing) return false
                val selected = associations.selection(route.id) ?: return false
                candidateWindow.clear()
                // ADR 0014: an explicitly selected and confirmed edit learns the word
                // through the ordinary encrypted channel with the session's
                // learning flag.  The Chinese table carries no reading, so the
                // value itself is the shortcut: it feeds frequency reranking
                // and phrase management but cannot surface through pinyin
                // prefix matching until the table gains a reading column.
                val record = if (learn && privacy.personalizationAllowed && privacy.learningAllowed) {
                    learnOnConfirmation { personalization.prepareLearning(selected.text, selected.text, language) }
                } else null
                if (!commitPredictableText(selected.commitText, record)) return false
                publish(EngineSnapshot.Empty)
            }
            is CandidateRoute.Kaomoji -> {
                if (language != InputLanguage.CHINESE || !privacy.suggestionsAllowed ||
                    route.personal && !privacy.personalizationAllowed) return false
                val stillAvailable = recoverable {
                    kaomojiCandidates.suggestions(state.snapshot.rawInput, privacy.personalizationAllowed)
                        .any { it.id == route.id && it.text == route.text }
                }.getOrDefault(false)
                if (!stillAvailable) { publish(rawEngineSnapshot); return false }
                if (!commitLocalCandidate(activeEngine, route.text)) return false
                publish(EngineSnapshot.Empty)
            }
            null -> return false
        }
        return revision == editRevision && pendingCommit == null
    }

    private fun commitLocalCandidate(activeEngine: InputEngine, text: String, onConfirmed: (() -> Unit)? = null): Boolean {
        if (!commitPredictableText(text, onConfirmed)) return false
        candidateWindow.clear()
        resetAfterCommit(activeEngine)
        return true
    }

    private fun handleSensitive(command: InputCommand) {
        handleEditorFallback(command)
    }

    private fun handleEditorFallback(command: InputCommand) {
        if (evaluatedFor == null) return
        associations.clear()
        val result = duringEdit { dispatchFallback(command) } ?: return
        publish(EngineSnapshot.Empty, directResult = result)
    }

    private fun dispatchFallback(command: InputCommand): CommitTextResult =
        when (command) {
            is InputCommand.Text -> connection.commitTextResult(command.value)
            is InputCommand.LiteralText -> connection.commitTextResult(command.value)
            is InputCommand.PairedText ->
                connection.commitPairedTextResult(command.opening + command.closing, command.opening.length)
            InputCommand.Backspace -> {
                if (privacy.isSensitive) connection.deleteWithoutReading() else connection.deleteBeforeCursor()
                CommitTextResult.ACCEPTED
            }
            InputCommand.Space -> connection.commitTextResult(" ")
            InputCommand.Enter -> { performEnterAction(); CommitTextResult.ACCEPTED }
            is InputCommand.SelectCandidate,
            is InputCommand.SelectReading,
            is InputCommand.ChangeCandidatePage,
            InputCommand.ReconvertLast,
            InputCommand.UndoSelection,
            InputCommand.InsertPinyinSeparator,
            InputCommand.SelectSyllable,
            is InputCommand.SelectComposition,
            -> CommitTextResult.ACCEPTED
        }

    private fun publish(
        engineSnapshot: EngineSnapshot,
        preserveModelRanking: Boolean = false,
        directResult: CommitTextResult = CommitTextResult.ACCEPTED,
    ) {
        if (pendingCommit != null) { publishPendingCommit(); return }
        rawEngineSnapshot = engineSnapshot
        val browsed = candidateWindow.snapshot(engineSnapshot)
        val composed = personalPaging.publish(
            browsed,
            personalization,
            language,
            canPersonalizeCandidates(),
            promotionThreshold = personalPromotionThreshold().coerceAtLeast(1),
        ) { text ->
            recoverableEngine { (engine as? CandidateTextNormalizer)?.normalizeCandidateText(text) ?: text }.getOrNull()
        }
        if (!associationsAllowed()) associations.clear()
        if (composed.isComposing) associations.hide()
        val associated = if (!composed.isComposing && composed.candidates.isEmpty() && associations.candidates.isNotEmpty())
            composed.copy(candidates = associations.candidates) else composed
        val unranked = when (language) {
            InputLanguage.ENGLISH -> withEnglishSpelling(associated)
            InputLanguage.CHINESE -> withKaomoji(associated)
        }
        // A personal refresh or declined page request may retain a model winner. New personal
        // priority, dictionary edits, browsing or privacy restrictions take precedence.
        val winner = state.snapshot.candidates.firstOrNull()?.id?.takeIf {
            preserveModelRanking && state.modelRanked && state.snapshot.rawInput == unranked.rawInput &&
                !candidateWindow.isBrowsing && !personalPaging.isBrowsing && !personalPaging.editsApplied &&
                !personalPaging.hasPersonalPriority && ModelRankingPolicy.eligible(
                    state.copy(snapshot = unranked, modelRanked = false),
                ).any { candidate -> candidate.id == it }
        }
        val visibleSnapshot = winner?.let { ModelRankingPolicy.promote(unranked, it) } ?: unranked
        // The update snapshot is the authoritative view for this event.  Do
        // not resolve engine candidates through the engine's mutable
        // `snapshot` property: adapters may publish that property lazily (or
        // expose a stale value after a native callback), which would make a
        // visible candidate unselectable or select the wrong index.
        rebuildRoutes(visibleSnapshot)
        state = InputSessionState(language, privacy, visibleSnapshot, languagePackKey, engine?.descriptor,
            canReconvert = recentComposition.available && !visibleSnapshot.isComposing,
            modelRanked = winner != null,
            candidateRevision = state.candidateRevision + 1,
            directCommitFailure = directResult.takeUnless { it == CommitTextResult.ACCEPTED })
        // Rendering cannot trigger conversion fallback. Ordinary observer faults
        // leave the published state usable; cancellation and fatal failures propagate.
        recoverable { onStateChanged(state) }
    }

    private fun withEnglishSpelling(snapshot: EngineSnapshot): EngineSnapshot {
        if (!privacy.predictionsAllowed || snapshot.rawInput.isEmpty() || snapshot.candidates.isEmpty()) return snapshot
        val typed = snapshot.rawInput
        val literal = snapshot.candidates.firstOrNull { it.text == typed && candidateWindow.route(it.id) != null }
        if (literal === snapshot.candidates.first() && snapshot.highlightedIndex == 0) return snapshot
        val rows = buildList {
            add(literal ?: Candidate("spelling:$typed", typed))
            snapshot.candidates.filterTo(this) { it.text != typed }
        }
        return snapshot.copy(candidates = rows, highlightedIndex = 0)
    }

    private fun withKaomoji(snapshot: EngineSnapshot): EngineSnapshot {
        // While dictionary filtering is unavailable Space must preserve the raw input.
        if (languagePackKey != null || !snapshot.isComposing || personalPaging.editsPending ||
            !privacy.suggestionsAllowed || engine?.descriptor?.id != "rime.luna-pinyin") return snapshot
        val input = snapshot.rawInput
        if (input.length !in 2..32 || input.any { it !in 'a'..'z' }) return snapshot
        val seen = snapshot.candidates.mapTo(HashSet()) { it.text }
        val extra = recoverable { kaomojiCandidates.suggestions(input, privacy.personalizationAllowed) }
            .getOrDefault(emptyList())
            .take(4).filter { it.text.isNotEmpty() && seen.add(it.text) }
            .map { Candidate("kaomoji:${it.id}", it.text) }
        return if (extra.isEmpty()) snapshot else snapshot.copy(candidates = snapshot.candidates + extra)
    }

    private fun commitUnconsumedKey(
        activeEngine: InputEngine,
        updateSnapshot: EngineSnapshot,
        beforeSnapshot: EngineSnapshot,
        text: String,
    ) {
        associations.clear()
        if (!flushUnconsumedComposition(activeEngine, updateSnapshot, beforeSnapshot)) return
        val result = duringEdit { connection.commitTextResult(text) } ?: return
        publish(rawEngineSnapshot, directResult = result)
    }

    private fun flushUnconsumedComposition(
        activeEngine: InputEngine,
        snapshot: EngineSnapshot,
        beforeSnapshot: EngineSnapshot = EngineSnapshot.Empty,
    ): Boolean {
        val effectiveSnapshot = snapshot.takeIf(EngineSnapshot::isComposing)
            ?: beforeSnapshot.takeIf(EngineSnapshot::isComposing)
            ?: return true
        val rawComposition = fallbackComposition(effectiveSnapshot)
        // A declined key can still clear the engine. If dispatch fails, the old
        // editor span must wait for recovery instead of accepting a fresh key.
        if (!commitRawComposition(rawComposition, preeditLost = !snapshot.isComposing)) return false
        resetAfterCommit(activeEngine)
        return whileCurrent { publish(EngineSnapshot.Empty) } != null
    }

    private fun reflectsCharacter(
        before: EngineSnapshot,
        after: EngineSnapshot,
        text: String,
    ): Boolean = text.isNotEmpty() && compositionInput(after) == compositionInput(before) + text

    private fun reflectsBackspace(before: EngineSnapshot, after: EngineSnapshot): Boolean {
        val previous = compositionInput(before)
        if (previous.isEmpty()) return false
        return compositionInput(after) == previous.dropLast(1)
    }

    private fun compositionInput(snapshot: EngineSnapshot): String =
        snapshot.rawInput.ifEmpty { snapshot.composition }

    private fun fallbackComposition(snapshot: EngineSnapshot): String =
        // Once a segment is selected, raw input still contains its original
        // reading. Falling back to that reading would discard the user's choice.
        if (snapshot.canUndoSelection && snapshot.composition.isNotEmpty()) snapshot.composition
        else snapshot.rawInput.ifBlank { snapshot.composition }

    private fun commitRawComposition(
        rawComposition: String,
        onConfirmed: (() -> Unit)? = null,
        preeditLost: Boolean = false,
    ): Boolean {
        associations.clear()
        // commitText replaces the composing span atomically. Clearing it first
        // destroys the unfinished input even when the replacement is rejected.
        if (rawComposition.isEmpty()) return false
        val result = commitWithLearning(rawComposition, onConfirmed) ?: return false
        if (!localCommitAccepted(rawComposition, result, preeditLost)) return false
        candidateWindow.clear()
        return true
    }

    private fun rebuildRoutes(snapshot: EngineSnapshot) {
        routes = snapshot.candidates.map { candidate ->
            if (language == InputLanguage.ENGLISH && candidate.id.startsWith("spelling:")) {
                CandidateRoute.EnglishSpelling
            } else if (candidate.kind == CandidateKind.NEXT_WORD) {
                CandidateRoute.Association(candidate.id)
            } else if (candidate.id.startsWith("kaomoji:")) {
                val id = candidate.id.removePrefix("kaomoji:")
                CandidateRoute.Kaomoji(id, candidate.text, id.startsWith("custom:"))
            } else if (candidate.id.startsWith("personal:")) {
                CandidateRoute.Personal(candidate.id.removePrefix("personal:"), candidate.text)
            } else {
                candidateWindow.route(candidate.id)?.let(CandidateRoute::Engine)
            }
        }
    }

    private fun startEngine(candidate: InputEngine): EngineSnapshot? = try {
        recoverableEngine {
            candidate.start(
                EditorContext(language, privacy.isSensitive, privacy.learningAllowed, editorInfo.packageName,
                    predictionsAllowed = privacy.predictionsAllowed),
            )
        }.getOrNull()
    } catch (failure: Throwable) {
        closeSafely(candidate)
        throw failure
    }

    private fun closeEngine() {
        pendingCommit = null
        associations.clear()
        candidateWindow.clear()
        personalPaging.clear()
        invalidateReconversion(publishState = false)
        val previous = engine
        engine = null
        previous?.let(::closeSafely)
    }

    private fun closeSafely(candidate: InputEngine) {
        recoverableEngine { candidate.close() }
    }

    private fun handlePendingCommit(command: InputCommand): Boolean {
        val pending = pendingCommit ?: return false
        when (command) {
            InputCommand.Backspace -> reset()
            InputCommand.Space, InputCommand.Enter, is InputCommand.SelectCandidate -> {
                val valid = command !is InputCommand.SelectCandidate || command.visibleIndex == 0
                // A deletion has its own explicit retry action, never a candidate or an Enter shortcut.
                if (valid && !pending.clearingComposition && pending.result == CommitTextResult.REJECTED) {
                    // A synchronous editor callback must not drive the already-advanced engine.
                    pendingCommit = pending.copy(retrying = true)
                    apply(pending.update, pending.learningShortcut, pending.allowLearning)
                } else publishPendingCommit()
            }
            // Never drive the advanced engine, overwrite the old editor span or
            // automatically retry a commit because another character arrived.
            else -> publishPendingCommit()
        }
        return true
    }

    private fun publishPendingCommit() {
        val pending = pendingCommit ?: return
        routes = emptyList()
        state = state.copy(snapshot = pending.visible, commitFailure = pending.result,
            clearingComposition = pending.clearingComposition,
            canReconvert = false, modelRanked = false, candidateRevision = state.candidateRevision + 1)
        recoverable { onStateChanged(state) }
    }

    private fun recoverFromEngineFailure(failedEngine: InputEngine): Boolean {
        val snapshot = state.snapshot.takeIf(EngineSnapshot::isComposing)
        if (engine === failedEngine) closeEngine() else closeSafely(failedEngine)
        if (snapshot != null) {
            val raw = fallbackComposition(snapshot)
            if (!commitRawComposition(raw, preeditLost = true)) return false
        } else {
            duringEdit { releaseEditor(PreeditCleanup.NONE) } ?: return false
        }
        return whileCurrent { publish(EngineSnapshot.Empty) } != null
    }

    private sealed interface CandidateRoute {
        data object EnglishSpelling : CandidateRoute
        data class Engine(val reference: CandidateWindow.Route) : CandidateRoute

        data class Personal(val id: String, val text: String) : CandidateRoute
        data class Association(val id: String) : CandidateRoute
        data class Kaomoji(val id: String, val text: String, val personal: Boolean) : CandidateRoute
    }

}

data class InputSessionState(
    val language: InputLanguage = InputLanguage.CHINESE,
    val privacy: SessionPrivacy = SessionPrivacy(
        isSensitive = false,
        suggestionsAllowed = true,
        learningAllowed = false,
        reason = dev.zeroinput.ime.core.privacy.PrivacyReason.USER_DISABLED,
    ),
    val snapshot: EngineSnapshot = EngineSnapshot.Empty,
    val languagePackKey: String? = null,
    val engineDescriptor: EngineDescriptor? = null,
    val canReconvert: Boolean = false,
    val candidateRevision: Long = 0,
    val modelRanked: Boolean = false,
    val commitFailure: CommitTextResult? = null,
    val directCommitFailure: CommitTextResult? = null,
    val clearingComposition: Boolean = false,
)
