package dev.zeroinput.engine.english

import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.EditorContext
import dev.zeroinput.engine.api.EngineDescriptor
import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.engine.api.EngineUpdate
import dev.zeroinput.engine.api.InputEngine
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.PageDirection
import java.util.Locale

/** Deterministic offline English word completion. */
class EnglishInputEngine private constructor(private val index: () -> Map<String, List<IndexedWord>>) : InputEngine {
    private constructor(prepared: Map<String, List<IndexedWord>>) : this({ prepared })
    constructor() : this(sharedIndex)
    constructor(lexicon: List<String>) : this(buildPrefixIndex(lexicon))

    override val descriptor = Descriptor
    override var snapshot = EngineSnapshot.Empty
        private set
    private var predictionsAllowed = true
    private var initialCapsLock = false
    private var page = 0
    private var completions: List<IndexedWord> = emptyList()

    override fun start(context: EditorContext): EngineSnapshot {
        predictionsAllowed = context.predictionsAllowed && !context.isSensitive
        return reset()
    }

    override fun handle(key: EngineKey): EngineUpdate = when (key) {
        is EngineKey.Character -> handleText(key.text, key.capsLock)
        EngineKey.Backspace -> handleBackspace()
        EngineKey.Space -> commitWithSuffix(" ")
        EngineKey.Enter -> if (snapshot.rawInput.isEmpty()) unhandled() else commitWithSuffix("")
    }

    override fun selectCandidate(index: Int): EngineUpdate = commitCandidate(index, " ")

    override fun selectCandidateBeforeSymbol(index: Int): EngineUpdate = commitCandidate(index, "")

    private fun commitCandidate(index: Int, suffix: String): EngineUpdate {
        val selected = snapshot.candidates.getOrNull(index) ?: return unhandled()
        return EngineUpdate(reset(), committedText = selected.text + suffix)
    }

    override fun changePage(direction: PageDirection): EngineUpdate {
        page = when (direction) {
            PageDirection.NEXT -> if (snapshot.hasNextPage) page + 1 else return unhandled()
            PageDirection.PREVIOUS -> if (snapshot.hasPreviousPage) page - 1 else return unhandled()
        }
        snapshot = publishPage(snapshot.rawInput)
        return EngineUpdate(snapshot)
    }

    override fun reset(): EngineSnapshot {
        page = 0
        initialCapsLock = false
        completions = emptyList()
        snapshot = EngineSnapshot.Empty
        return snapshot
    }

    override fun close() {
        reset()
    }

    override fun acceptsCompositionCharacter(character: Char): Boolean =
        character in 'a'..'z' || character in 'A'..'Z' || character == '\''

    private fun handleText(text: String, capsLock: Boolean): EngineUpdate {
        if (text.length == 1 && acceptsCompositionCharacter(text[0])) {
            if (snapshot.rawInput.length >= MAX_BUFFER_LENGTH) return unhandled()
            if (snapshot.rawInput.isEmpty()) initialCapsLock = capsLock && text[0].isUpperCase()
            return edit(snapshot.rawInput + text)
        }
        return commitWithSuffix(text)
    }

    private fun handleBackspace(): EngineUpdate {
        if (snapshot.rawInput.isEmpty()) return unhandled()
        return edit(snapshot.rawInput.dropLast(1))
    }

    private fun commitWithSuffix(suffix: String): EngineUpdate {
        val word = snapshot.rawInput
        return EngineUpdate(reset(), committedText = word + suffix, learningText = word)
    }

    private fun edit(typed: String): EngineUpdate {
        if (typed.isEmpty()) return EngineUpdate(reset())
        page = 0
        snapshot = if (predictionsAllowed) {
            // Pin this public list across page changes, even if warm-up finishes in between.
            completions = lookup(typed.lowercase(Locale.ROOT))
            publishPage(typed)
        } else {
            EngineSnapshot(rawInput = typed, composition = typed)
        }
        return EngineUpdate(snapshot)
    }

    private fun lookup(typed: String): List<IndexedWord> {
        val prepared = index()
        if (typed.length <= PREFIX_LENGTH) return prepared[typed].orEmpty()
        val group = prepared[typed.take(PREFIX_LENGTH)] ?: return emptyList()
        if (group.size > MAX_FILTER) return prepared[typed].orEmpty()
        return group.filter { it.word.length > typed.length && it.word.startsWith(typed) }
    }

    private fun publishPage(typed: String): EngineSnapshot {
        val from = page * PAGE_SIZE
        val count = 1 + completions.size
        val allCaps = typed.none(Char::isLowerCase) && (initialCapsLock || typed.count(Char::isUpperCase) > 1)
        val candidates = List(minOf(PAGE_SIZE, count - from)) { offset ->
            val position = from + offset
            if (position == 0) {
                Candidate("english:0:$typed", typed, score = EXACT_INPUT_SCORE)
            } else {
                val entry = completions[position - 1]
                val display = when {
                    allCaps -> entry.word.uppercase(Locale.ROOT)
                    typed.first().isUpperCase() -> entry.word.replaceFirstChar { it.uppercase(Locale.ROOT) }
                    else -> entry.word
                }
                Candidate("english:$position:${entry.word}", display, score = LEXICON_SCORE_BASE - entry.index)
            }
        }
        return EngineSnapshot(
            rawInput = typed,
            composition = typed,
            candidates = candidates,
            hasPreviousPage = page > 0,
            hasNextPage = from + candidates.size < count,
        )
    }

    private fun unhandled() = EngineUpdate(snapshot, consumed = false)

    companion object {
        private const val PAGE_SIZE = 8
        private const val EXACT_INPUT_SCORE = Int.MAX_VALUE
        private const val LEXICON_SCORE_BASE = 100_000
        private const val MAX_BUFFER_LENGTH = 64

        @Volatile private var availableIndex: Map<String, List<IndexedWord>> = emptyMap()
        private val sharedIndex by lazy { buildPrefixIndex(DefaultEnglishLexicon.words).also { availableIndex = it } }
        internal fun prepareIndex() { sharedIndex }
        internal fun immediate() = EnglishInputEngine { availableIndex }

        private const val PREFIX_LENGTH = 3
        private const val MAX_FILTER = 16

        private fun buildPrefixIndex(words: List<String>): Map<String, List<IndexedWord>> {
            val index = HashMap<String, MutableList<IndexedWord>>()
            words.asSequence().map { it.trim().lowercase(Locale.ROOT) }
                .filter { it.isNotEmpty() && it.all { c -> c.isLetter() || c == '\'' } }.distinct().forEachIndexed { position, word ->
                val entry = IndexedWord(word, position)
                for (length in 1..minOf(PREFIX_LENGTH, word.lastIndex)) {
                    index.getOrPut(word.substring(0, length)) { ArrayList() }.add(entry)
                }
            }
            // Only crowded groups need a full suffix index. Keep per-key filtering strictly bounded.
            val crowded = index.filter { (key, entries) -> key.length == PREFIX_LENGTH && entries.size > MAX_FILTER }
            for (group in crowded.values) for (entry in group) {
                for (length in PREFIX_LENGTH + 1 until entry.word.length) {
                    index.getOrPut(entry.word.substring(0, length)) { ArrayList() }.add(entry)
                }
            }
            return index
        }

        val Descriptor = EngineDescriptor(
            id = "zeroinput.english",
            displayName = "ZeroInput English",
            version = "1",
            languages = setOf(InputLanguage.ENGLISH),
        )
    }

    private data class IndexedWord(val word: String, val index: Int)

}
