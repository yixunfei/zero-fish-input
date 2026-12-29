package dev.zeroinput.engine.rime

import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.EditorContext
import dev.zeroinput.engine.api.EngineDescriptor
import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.engine.api.EngineUpdate
import dev.zeroinput.engine.api.InputEngine
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.PageDirection
import dev.zeroinput.engine.api.CandidateTextNormalizer
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.ChineseKeyboardLayout
import dev.zeroinput.engine.api.ChineseScript
import dev.zeroinput.engine.api.EngineCapability
import dev.zeroinput.engine.api.ReadingSelectionEngine
import dev.zeroinput.engine.api.CompositionEditingEngine
import dev.zeroinput.engine.api.CompositionCursorEngine
import dev.zeroinput.engine.api.CompositionSelection
import dev.zeroinput.engine.api.DoublePinyinScheme
import dev.zeroinput.engine.api.PinyinCandidateMatch

internal class RimeInputEngine(
    schemaId: String = "zeroinput_pinyin",
    private val options: ChineseInputOptions = ChineseInputOptions(),
    private val onNativeFailure: (Throwable) -> Unit = {},
    private val onClosed: () -> Unit = {},
    private val nineKeyReadings: NineKeyReadings? = null,
) : InputEngine, CandidateTextNormalizer, ReadingSelectionEngine, CompositionEditingEngine, CompositionCursorEngine {
    private var sessionId = NativeRimeBridge.nativeCreateSession(schemaId).also {
        check(it != 0L) { "Unable to create a Rime session" }
    }
    private var currentSnapshot = EngineSnapshot.Empty
    private var hasFixedSelection = false
    private val readingHistory = ArrayDeque<Pair<String, String>>()
    private val selectedIndices = mutableListOf<SelectedSegment>()
    private var pageNumber = 0
    private var caretPosition = 0
    private var selectingSyllable = false
    private val fullPinyin = options.keyboardLayout == ChineseKeyboardLayout.FULL &&
        options.effectiveDoublePinyinScheme == DoublePinyinScheme.OFF

    override val descriptor = Descriptor

    override val snapshot: EngineSnapshot
        get() = currentSnapshot

    override fun start(context: EditorContext): EngineSnapshot = nativeCall {
        NativeRimeBridge.nativeSetOptions(sessionId, options.script == ChineseScript.SIMPLIFIED, !options.chinesePunctuation)
        NativeRimeBridge.nativeClearComposition(sessionId)
        hasFixedSelection = false
        readingHistory.clear()
        clearSelectionHistory()
        readUpdate(false)
        currentSnapshot
    }

    override fun acceptsCompositionCharacter(character: Char): Boolean =
        character.isLetterOrDigit() || character == '\'' ||
            character == ';' && options.effectiveDoublePinyinScheme == dev.zeroinput.engine.api.DoublePinyinScheme.MICROSOFT

    override fun handle(key: EngineKey): EngineUpdate = nativeCall {
        editComposition(key)?.let { return it }
        if (key == EngineKey.Enter) {
            val raw = currentSnapshot.rawInput
            return if (raw.isEmpty()) EngineUpdate(currentSnapshot, consumed = false)
                else EngineUpdate(reset(), committedText = raw, learnable = false)
        }
        if (key == EngineKey.Space && currentSnapshot.candidates.isNotEmpty()) {
            return selectCandidate(currentSnapshot.highlightedIndex)
        }
        // Selecting a smaller candidate temporarily moves Rime's caret. Ordinary
        // typing/deletion resumes at the end of the visible preedit, not at that
        // hidden boundary where repeated Backspace would eventually do nothing.
        if (selectingSyllable) {
            NativeRimeBridge.nativeProcessKey(sessionId, KEY_END, 0)
            selectingSyllable = false
            readUpdate(false)
        }
        val input = currentSnapshot.rawInput
        if (input.length >= MAX_INPUT && key is EngineKey.Character && key.text.any {
            it.isLetter() || it == '\'' ||
                options.effectiveDoublePinyinScheme == dev.zeroinput.engine.api.DoublePinyinScheme.MICROSOFT && it == ';' ||
                options.keyboardLayout == ChineseKeyboardLayout.NINE_KEY && it in '2'..'9'
        }) {
            return EngineUpdate(currentSnapshot, consumed = false)
        }
        if (key == EngineKey.Backspace) {
            // A later selection may have followed more typing. Undo only at this segment's boundary.
            if (selectedIndices.lastOrNull()?.inputLength == input.length) return undoSelection()
            val previous = readingHistory.lastOrNull()
            if (previous != null && currentSnapshot.rawInput == previous.second) {
                val consumed = NativeRimeBridge.nativeSetInput(sessionId, previous.first)
                if (consumed) readingHistory.removeLast()
                return readUpdate(consumed)
            }
        }
        val (keyCode, modifiers) = when (key) {
            is EngineKey.Character -> key.text.singleOrNull()?.lowercaseChar()?.code?.let { it to 0 }
                ?: return EngineUpdate(currentSnapshot, consumed = false)
            EngineKey.Backspace -> KEY_BACKSPACE to 0
            EngineKey.Space -> KEY_SPACE to 0
            EngineKey.Enter -> error("Enter is handled before native key dispatch")
        }
        val consumed = NativeRimeBridge.nativeProcessKey(sessionId, keyCode, modifiers)
        readUpdate(consumed, learningRawInput = input)
    }

    override fun selectCandidate(index: Int): EngineUpdate = nativeCall {
        // Every selected segment consumes at least one code unit. Never mutate the native
        // composition if we cannot retain its replay step for Undo.
        if (index !in currentSnapshot.candidates.indices || selectedIndices.size >= MAX_INPUT)
            return EngineUpdate(currentSnapshot, consumed = false)
        val input = currentSnapshot.rawInput
        val absoluteIndex = pageNumber * options.candidatePageSize + index
        val reading = committedReading(index)
        val learningInput = learningInput(input, index)
        val segment = SelectedSegment(absoluteIndex, caretPosition, input.length, currentSnapshot.candidates[index].comment)
        val consumed = NativeRimeBridge.nativeSelectAbsoluteCandidate(sessionId, absoluteIndex)
        if (consumed) {
            selectingSyllable = false
            hasFixedSelection = true
            readingHistory.clear()
            selectedIndices += segment
        }
        val update = readUpdate(consumed)
        if (!consumed || update.committedText.isEmpty()) update.copy(learnable = false)
        else update.copy(committedInput = reading.ifBlank { input }, learnable = reading.isNotEmpty(),
            learningInput = learningInput)
    }

    override fun restoreComposition(input: String): EngineUpdate = nativeCall {
        if (input.isEmpty() || input.length > MAX_INPUT) return EngineUpdate(currentSnapshot, consumed = false)
        val consumed = NativeRimeBridge.nativeSetInput(sessionId, input)
        selectingSyllable = false
        clearSelectionHistory()
        readingHistory.clear()
        hasFixedSelection = false
        readUpdate(consumed)
    }

    override fun selectComposition(selection: CompositionSelection): EngineUpdate = nativeCall {
        if (currentSnapshot.selection == null || !selection.isValidFor(currentSnapshot.rawInput))
            return EngineUpdate(currentSnapshot, consumed = false)
        val input = currentSnapshot.rawInput
        // set_input alone can retain Rime's confirmed segments when the reading is unchanged.
        if (currentSnapshot.canUndoSelection) NativeRimeBridge.nativeClearComposition(sessionId)
        val restored = restoreComposition(input)
        if (!restored.consumed) return restored
        currentSnapshot = restored.snapshot.copy(selection = selection)
        EngineUpdate(currentSnapshot)
    }

    private fun editComposition(key: EngineKey): EngineUpdate? {
        val edit = PinyinCompositionEdits.replacement(currentSnapshot, key,
            options.effectiveDoublePinyinScheme == dev.zeroinput.engine.api.DoublePinyinScheme.MICROSOFT) ?: return null
        if (edit.input == currentSnapshot.rawInput) {
            currentSnapshot = currentSnapshot.copy(selection = CompositionSelection(edit.caret))
            return EngineUpdate(currentSnapshot)
        }
        val update = if (edit.input.isEmpty()) EngineUpdate(reset()) else restoreComposition(edit.input)
        currentSnapshot = update.snapshot.copy(selection = if (update.snapshot.isComposing)
            CompositionSelection(edit.caret) else null)
        return update.copy(snapshot = currentSnapshot, consumed = true)
    }

    override fun undoSelection(): EngineUpdate = nativeCall {
        if (selectedIndices.isEmpty()) return EngineUpdate(currentSnapshot, consumed = false)
        selectedIndices.removeAt(selectedIndices.lastIndex)
        val input = currentSnapshot.rawInput
        NativeRimeBridge.nativeClearComposition(sessionId)
        NativeRimeBridge.nativeSetInput(sessionId, input)
        for (step in selectedIndices) {
            if (!NativeRimeBridge.nativeSetCaret(sessionId, step.caret) ||
                !NativeRimeBridge.nativeSelectAbsoluteCandidate(sessionId, step.index)) {
                NativeRimeBridge.nativeClearComposition(sessionId)
                NativeRimeBridge.nativeSetInput(sessionId, input)
                clearSelectionHistory()
                break
            }
        }
        hasFixedSelection = selectedIndices.isNotEmpty()
        if (hasFixedSelection && selectedIndices.last().inputLength < input.length) {
            // End also tells Rime that editing followed this selection. Setting the caret
            // alone lets the next Backspace reopen it instead of deleting the suffix.
            NativeRimeBridge.nativeProcessKey(sessionId, KEY_END, 0)
        }
        selectingSyllable = false
        readingHistory.clear()
        readUpdate(true)
    }

    override fun selectSyllable(): EngineUpdate = nativeCall {
        if (!currentSnapshot.isComposing) return EngineUpdate(currentSnapshot, consumed = false)
        NativeRimeBridge.nativeProcessKey(sessionId, KEY_END, 0)
        val consumed = NativeRimeBridge.nativeProcessKey(sessionId, KEY_RIGHT, CONTROL_MASK)
        selectingSyllable = consumed
        readUpdate(consumed)
    }

    private fun committedReading(index: Int): String {
        val suffix = currentSnapshot.candidates.getOrNull(index)?.comment?.let(::canonicalReading).orEmpty()
        val prefix = selectedIndices.map { canonicalReading(it.reading) }
        if (suffix.isEmpty() || prefix.any(String::isEmpty)) return ""
        return prefix.joinToString("") + suffix
    }

    private fun learningInput(raw: String, index: Int): String {
        val suffix = currentSnapshot.candidates.getOrNull(index)?.comment.orEmpty()
        val reading = (selectedIndices.map { it.reading } + suffix).filter(String::isNotBlank).joinToString(" ")
        return if (reading.isEmpty()) "" else RimeLearningInput.choose(raw, reading, options)
    }

    private data class SelectedSegment(val index: Int, val caret: Int, val inputLength: Int, val reading: String)

    private fun clearSelectionHistory() = selectedIndices.clear()

    override fun selectReading(index: Int): EngineUpdate = nativeCall {
        val reading = currentSnapshot.readings.getOrNull(index) ?: return EngineUpdate(currentSnapshot, consumed = false)
        val before = currentSnapshot.rawInput
        val input = nineKeyReadings?.replace(before, reading)
            ?: return EngineUpdate(currentSnapshot, consumed = false)
        val consumed = NativeRimeBridge.nativeSetInput(sessionId, input)
        if (consumed) {
            if (readingHistory.size == 64) readingHistory.removeFirst()
            readingHistory.addLast(before to input)
        }
        readUpdate(consumed)
    }

    override fun changePage(direction: PageDirection): EngineUpdate = nativeCall {
        val selection = currentSnapshot.selection
        val consumed = NativeRimeBridge.nativeChangePage(
            sessionId,
            backwards = direction == PageDirection.PREVIOUS,
        )
        val update = readUpdate(consumed)
        currentSnapshot = update.snapshot.copy(selection = selection)
        update.copy(snapshot = currentSnapshot)
    }

    internal fun browsePage(page: Int): EngineUpdate = nativeCall {
        if (page < 0) return EngineUpdate(currentSnapshot, consumed = false)
        val result = NativeRimeBridge.nativeCandidatePage(
            sessionId,
            page,
            options.candidatePageSize,
            options.script == ChineseScript.SIMPLIFIED,
        )
        if (result.texts.isEmpty()) return EngineUpdate(currentSnapshot, consumed = false)
        pageNumber = page
        currentSnapshot = currentSnapshot.copy(candidates = candidates(result), highlightedIndex = 0,
            hasPreviousPage = page > 0, hasNextPage = result.hasNext)
        EngineUpdate(currentSnapshot)
    }

    override fun reset(): EngineSnapshot = nativeCall {
        NativeRimeBridge.nativeClearComposition(sessionId)
        selectingSyllable = false
        hasFixedSelection = false
        readingHistory.clear()
        clearSelectionHistory()
        currentSnapshot = EngineSnapshot.Empty
        currentSnapshot
    }

    override fun close() {
        selectingSyllable = false
        val id = sessionId
        sessionId = 0L
        currentSnapshot = EngineSnapshot.Empty
        if (id != 0L) {
            readingHistory.clear()
            clearSelectionHistory()
            try {
                NativeRimeBridge.nativeDestroySession(id)
            } finally {
                onClosed()
            }
        }
    }

    override fun normalizeCandidateText(text: String): String = nativeCall {
        NativeRimeBridge.nativeConvertText(text, options.script == ChineseScript.SIMPLIFIED)
    }

    private fun readUpdate(consumed: Boolean, learningRawInput: String? = null): EngineUpdate {
        val update = NativeRimeBridge.nativeReadUpdate(
            sessionId,
            options.script == ChineseScript.SIMPLIFIED,
            includeSpelling = fullPinyin,
        )
        // Capture the old selection only on commit, before replacing it.
        val committed = learningRawInput != null && update.committedText.isNotEmpty()
        val reading = if (committed) committedReading(currentSnapshot.highlightedIndex) else ""
        val learning = if (committed) learningInput(learningRawInput.orEmpty(), currentSnapshot.highlightedIndex) else ""
        pageNumber = update.pageNumber
        caretPosition = update.caretPosition
        if (update.rawInput.isEmpty()) {
            selectingSyllable = false
            hasFixedSelection = false
            readingHistory.clear()
            clearSelectionHistory()
        }
        currentSnapshot = EngineSnapshot(
            rawInput = update.rawInput,
            composition = update.composition,
            candidates = candidates(update, fullPinyin),
            highlightedIndex = update.highlightedIndex,
            hasPreviousPage = update.candidates.isNotEmpty() && update.pageNumber > 0,
            hasNextPage = update.candidates.isNotEmpty() && !update.lastPage,
            readings = if (hasFixedSelection) emptyList() else nineKeyReadings?.choices(update.rawInput, update.comments).orEmpty(),
            canUndoSelection = selectedIndices.isNotEmpty(),
            canSelectSyllable = update.rawInput.isNotEmpty(),
            selection = if (options.keyboardLayout == ChineseKeyboardLayout.FULL && update.rawInput.isNotEmpty())
                CompositionSelection(update.rawInput.length) else null,
        )
        return EngineUpdate(currentSnapshot, update.committedText, consumed || update.committedText.isNotEmpty(),
            committedInput = if (committed) reading.ifBlank { learningRawInput.orEmpty() } else "",
            learnable = !committed || reading.isNotEmpty(), learningInput = learning)
    }

    private inline fun <T> nativeCall(block: () -> T): T = try {
        block()
    } catch (error: Throwable) {
        onNativeFailure(error)
        throw error
    }

    internal companion object {
        private const val MAX_INPUT = 128

        fun candidates(page: NativeCandidatePage): List<Candidate> = page.texts.mapIndexed { index, text ->
            candidate(index, text, page.comments.getOrElse(index) { "" }, null)
        }

        fun candidates(update: NativeRimeUpdate, fullPinyin: Boolean): List<Candidate> =
            update.candidates.mapIndexed { index, text ->
                val comment = update.comments.getOrElse(index) { "" }
                candidate(index, text, comment, if (fullPinyin) pinyinMatch(update, index, comment) else null)
            }

        private fun pinyinMatch(update: NativeRimeUpdate, index: Int, reading: String): PinyinCandidateMatch? {
            if (reading.isEmpty()) return null
            val start = update.spellingRanges.getOrNull(index * 2) ?: return null
            val end = update.spellingRanges.getOrNull(index * 2 + 1) ?: return null
            val raw = update.rawInput
            if (start < 0 || end <= start || end > raw.length) return null
            val spelling = update.spellings.getOrNull(index).orEmpty()
            if (spelling.replace(" ", "") != raw.substring(start, end)) return null
            val exact = end == raw.length && spelling.replace('\'', ' ').trimEnd() == reading
            return PinyinCandidateMatch(spelling, start, end, exact)
        }

        private fun canonicalReading(value: String): String = value.filterNot { it == ' ' || it == '\'' }
            .takeIf { it.isNotEmpty() && it.length <= 128 && it.all { ch -> ch in 'a'..'z' } }.orEmpty()

        private fun candidate(index: Int, text: String, comment: String, match: PinyinCandidateMatch?): Candidate {
            val compact = canonicalReading(comment)
            val reading = when {
                compact.isEmpty() -> null
                compact.length == comment.length -> compact
                else -> buildString(comment.length) {
                    var separator = false
                    for (ch in comment) {
                        if (ch == ' ' || ch == '\'') separator = isNotEmpty()
                        else {
                            if (separator) append(' ')
                            append(ch)
                            separator = false
                        }
                    }
                }
            }
            return Candidate("rime:$index:$text", text, comment, input = compact, pinyinMatch = match,
                dictionaryReading = reading)
        }

        const val KEY_BACKSPACE = 0xff08
        const val KEY_RETURN = 0xff0d
        const val KEY_SPACE = 0x20
        const val KEY_END = 0xff57
        const val KEY_RIGHT = 0xff53
        const val CONTROL_MASK = 4

        val Descriptor = EngineDescriptor(
            id = "rime.luna-pinyin",
            displayName = "Rime 全拼",
            version = "1.13.1-adapter1",
            languages = setOf(InputLanguage.CHINESE),
            capabilities = setOf(EngineCapability.CHINESE_SCRIPT, EngineCapability.ABBREVIATED_PINYIN,
                EngineCapability.FUZZY_PINYIN, EngineCapability.PUNCTUATION_MODE, EngineCapability.CANDIDATE_PAGE_SIZE,
                EngineCapability.NINE_KEY_PINYIN, EngineCapability.TYPO_CORRECTION,
                EngineCapability.SEGMENT_SELECTION, EngineCapability.DOUBLE_PINYIN),
        )
    }
}
