package dev.zeroinput.engine.rime

import dev.zeroinput.engine.api.*

/** Small, immediately available engine used while the public native dictionary warms up. */
internal class FallbackPinyinEngine(
    options: ChineseInputOptions = ChineseInputOptions(),
) : InputEngine, CompositionEditingEngine, CompositionCursorEngine {
    private val nineKey = options.keyboardLayout == ChineseKeyboardLayout.NINE_KEY
    private val cursorEditing = options.keyboardLayout == ChineseKeyboardLayout.FULL
    private val pageSize = options.candidatePageSize
    private val doublePinyinScheme = options.effectiveDoublePinyinScheme
    private val fullPinyin = !nineKey && doublePinyinScheme == DoublePinyinScheme.OFF
    private val abbreviatedPinyin = fullPinyin && options.abbreviatedPinyin
    private val readingIndex = buildReadings(options)
    private val completionIndex = buildCompletions(readingIndex)
    private val syllableIndex = readingIndex.mapValues { (_, entries) ->
        entries.filter { (reading, _) -> reading !in compoundSyllables }
    }.filterValues { it.isNotEmpty() }
    private val longestSyllable = syllableIndex.keys.maxOf { it.length }
    private val input = StringBuilder()
    private val segments = ArrayDeque<Segment>()
    private var page = 0
    private var choices = emptyList<Choice>()
    override var snapshot = EngineSnapshot.Empty
        private set

    override val descriptor = EngineDescriptor(
        id = "zeroinput.pinyin-fallback",
        displayName = "内置全拼（降级）",
        version = "3",
        languages = setOf(InputLanguage.CHINESE),
        isFallback = true,
        capabilities = setOf(
            EngineCapability.SEGMENT_SELECTION,
            EngineCapability.CANDIDATE_PAGE_SIZE,
            EngineCapability.FUZZY_PINYIN,
            EngineCapability.DOUBLE_PINYIN,
        ) + when {
            nineKey -> setOf(EngineCapability.NINE_KEY_PINYIN)
            fullPinyin -> setOf(EngineCapability.ABBREVIATED_PINYIN)
            else -> emptySet()
        },
    )

    override fun start(context: EditorContext): EngineSnapshot = reset()

    override fun acceptsCompositionCharacter(character: Char): Boolean =
        character in 'a'..'z' || character in 'A'..'Z' || character == '\'' ||
            nineKey && character in '2'..'9' ||
            character == ';' && doublePinyinScheme == DoublePinyinScheme.MICROSOFT && input.isNotEmpty()

    override fun handle(key: EngineKey): EngineUpdate = when (key) {
        is EngineKey.Character -> character(key)
        EngineKey.Backspace -> editComposition(key) ?: backspace()
        EngineKey.Space -> if (snapshot.candidates.isNotEmpty()) selectCandidate(0) else commitLiteral(" ")
        EngineKey.Enter -> if (input.isNotEmpty()) commitRawInput()
            else EngineUpdate(snapshot, consumed = false)
    }

    override fun selectCandidate(index: Int): EngineUpdate {
        if (index !in snapshot.candidates.indices) return EngineUpdate(snapshot, consumed = false)
        val choice = choices.getOrNull(page * pageSize + index) ?: return EngineUpdate(snapshot, consumed = false)
        segments.addLast(Segment(choice, input.length))
        if (consumedLength() >= input.length) {
            val text = segments.joinToString("") { it.choice.text }
            val reading = segments.joinToString("") { it.choice.reading }
            // Double pinyin indexes physical codes. The canonical reading is for learning only.
            val code = if (doublePinyinScheme == DoublePinyinScheme.OFF) reading else input.toString()
            return EngineUpdate(reset(), text, committedInput = code, learningInput = reading)
        }
        return refresh()
    }

    override fun selectCandidateBeforeSymbol(index: Int): EngineUpdate {
        val selected = selectCandidate(index)
        // A partial choice fixes just the visible segment. Preserve the unchosen suffix literally.
        return if (selected.consumed && selected.snapshot.isComposing) commitLiteral("") else selected
    }

    override fun changePage(direction: PageDirection): EngineUpdate {
        val target = page + if (direction == PageDirection.NEXT) 1 else -1
        if (target < 0 || target * pageSize >= choices.size) return EngineUpdate(snapshot, consumed = false)
        page = target
        val selection = snapshot.selection
        val update = render()
        snapshot = update.snapshot.copy(selection = selection)
        return update.copy(snapshot = snapshot)
    }

    override fun restoreComposition(input: String): EngineUpdate {
        if (input.length !in 1..MAX_INPUT || input.any { it !in 'a'..'z' && it !in '2'..'9' && it != '\'' &&
                !(doublePinyinScheme == DoublePinyinScheme.MICROSOFT && it == ';') }) {
            return EngineUpdate(snapshot, consumed = false)
        }
        reset()
        this.input.append(input)
        return refresh()
    }

    override fun undoSelection(): EngineUpdate {
        if (segments.isEmpty()) return EngineUpdate(snapshot, consumed = false)
        segments.removeLast()
        return refresh()
    }

    override fun selectComposition(selection: CompositionSelection): EngineUpdate {
        if (snapshot.selection == null || !selection.isValidFor(snapshot.rawInput))
            return EngineUpdate(snapshot, consumed = false)
        segments.clear()
        refresh()
        snapshot = snapshot.copy(selection = selection)
        return EngineUpdate(snapshot)
    }

    private fun editComposition(key: EngineKey): EngineUpdate? {
        val edit = PinyinCompositionEdits.replacement(snapshot, key,
            doublePinyinScheme == DoublePinyinScheme.MICROSOFT) ?: return null
        if (edit.input == snapshot.rawInput) {
            snapshot = snapshot.copy(selection = CompositionSelection(edit.caret))
            return EngineUpdate(snapshot)
        }
        val update = if (edit.input.isEmpty()) EngineUpdate(reset()) else restoreComposition(edit.input)
        snapshot = update.snapshot.copy(selection = if (update.snapshot.isComposing) CompositionSelection(edit.caret) else null)
        return update.copy(snapshot = snapshot, consumed = true)
    }

    override fun selectSyllable(): EngineUpdate {
        if (input.isEmpty()) return EngineUpdate(snapshot, consumed = false)
        return refresh(syllableOnly = true)
    }

    override fun reset(): EngineSnapshot {
        input.clear()
        segments.clear()
        choices = emptyList()
        page = 0
        snapshot = EngineSnapshot.Empty
        return snapshot
    }

    override fun close() { reset() }

    private fun character(key: EngineKey.Character): EngineUpdate {
        val code = key.text.singleOrNull() ?: return commitLiteral(key.text)
        if (!acceptsCompositionCharacter(code)) {
            if (code.isLetterOrDigit() || code.isWhitespace() || snapshot.candidates.isEmpty()) return commitLiteral(key.text)
            val selected = selectCandidateBeforeSymbol(snapshot.highlightedIndex)
            return selected.copy(committedText = selected.committedText + key.text, learningText = selected.committedText)
        }
        editComposition(key)?.let { return it }
        if (input.length == MAX_INPUT) return EngineUpdate(snapshot, consumed = false)
        input.append(code.lowercaseChar())
        return refresh()
    }

    private fun backspace(): EngineUpdate {
        if (input.isEmpty()) return EngineUpdate(snapshot, consumed = false)
        if (segments.lastOrNull()?.inputLength == input.length) return undoSelection()
        input.deleteCharAt(input.lastIndex)
        return refresh()
    }

    private fun commitLiteral(suffix: String): EngineUpdate {
        val value = segments.joinToString("") { it.choice.text } + input.substring(consumedLength()) + suffix
        return EngineUpdate(reset(), value, learnable = false)
    }

    private fun commitRawInput(): EngineUpdate {
        val raw = input.toString()
        return EngineUpdate(reset(), raw, learnable = false)
    }

    private fun consumedLength(): Int = segments.sumOf { it.choice.consumed }

    private fun refresh(syllableOnly: Boolean = false): EngineUpdate {
        val consumed = consumedLength()
        val remaining = input.substring(consumed)
        val leading = remaining.takeWhile { it == '\'' }.length
        val raw = remaining.drop(leading)
        val code = lookupCode(raw)
        val complete = readingIndex[code].orEmpty()
        if (syllableOnly) {
            val phrase = complete.firstOrNull { it.first in compoundSyllables }
            if (phrase != null) {
                val split = splitPhrase(phrase, code, raw, leading)
                if (split.isEmpty()) return EngineUpdate(snapshot, consumed = false)
                choices = split
                page = 0
                return render()
            }
        }
        val found = ArrayList<Choice>()
        // A split may supply a character absent from the standalone lexicon. Its
        // keys are valid only for the original suffix, never for extended input.
        segments.lastOrNull()?.takeIf { it.inputLength == input.length }?.choice?.next?.let(found::add)
        if (!syllableOnly) {
            val recovered = if (leading == 0 && consumed == 0) mixedRecovery(raw) else emptyList()
            for ((reading, words) in complete + recovered + completionIndex[code].orEmpty()) {
                words.forEach { found += Choice(it, reading, remaining.length) }
            }
        }
        // An explicit separator also terminates an abbreviated initial, so selecting
        // its candidate must leave the next syllable in the composition.
        val prefixIndex = if (syllableOnly) syllableIndex else readingIndex
        val boundary = raw.indexOf('\'')
        val first = if (boundary > 0) raw.take(boundary) else ""
        val initials = if (abbreviatedPinyin && (first.length == 1 || first in setOf("zh", "ch", "sh")))
            completionIndex[first].orEmpty().filter { (reading, _) -> reading !in compoundSyllables } else emptyList()
        val prefixes = (1..raw.length).filter {
            raw[it - 1] != '\'' && (lookupCode(raw.take(it)) in prefixIndex || it == boundary && initials.isNotEmpty())
        }
        val lengths = if (syllableOnly) listOfNotNull(firstSyllable(raw, boundary, prefixes)) else prefixes.reversed()
        for (length in lengths) {
            val prefix = lookupCode(raw.take(length))
            val trailing = raw.drop(length).takeWhile { it == '\'' }.length
            for ((reading, words) in prefixIndex[prefix].orEmpty() + (if (length == boundary) initials else emptyList())) {
                words.forEach { found += Choice(it, reading, leading + length + trailing) }
            }
        }
        if (syllableOnly && found.isEmpty()) return EngineUpdate(snapshot, consumed = false)
        page = 0
        choices = found.distinctBy { it.text to it.consumed }
        return render()
    }

    private fun splitPhrase(
        phrase: Pair<String, List<String>>,
        code: String,
        raw: String,
        leading: Int,
    ): List<Choice> {
        // Paired spellings in the index already know the physical split for
        // fuzzy matches, abbreviations, double pinyin and nine-key digits.
        val boundary = code.indexOf('\'').takeIf { it > 0 } ?: (1 until code.length).firstOrNull { offset ->
            phrase in readingIndex[code.take(offset) + "'" + code.drop(offset)].orEmpty()
        } ?: return emptyList()
        val parts = compoundSyllables.getValue(phrase.first)
        val suffixLength = raw.drop(boundary).trimStart('\'').length
        val consumed = leading + raw.length - suffixLength
        val aligned = phrase.second.mapNotNull { word ->
            if (word.codePointCount(0, word.length) != 2) return@mapNotNull null
            val split = word.offsetByCodePoints(0, 1)
            val next = Choice(word.drop(split), parts.last(), suffixLength)
            Choice(word.take(split), parts.first(), consumed, next)
        }
        val next = aligned.firstOrNull()?.next ?: return emptyList()
        val others = syllableIndex[code.take(boundary)].orEmpty().flatMap { (reading, words) ->
            words.map { Choice(it, reading, consumed, next) }
        }
        return (aligned + others).distinctBy { it.text }
    }

    private fun firstSyllable(raw: String, boundary: Int, prefixes: List<Int>): Int? {
        val end = if (boundary < 0) raw.length else boundary
        if (end in prefixes) return end
        if (prefixes.isEmpty()) return null
        // Prefer the longest split that still parses the remaining keys (e.g. a + ni,
        // not an + i). Only the final syllable of unfinished input may be incomplete.
        val usable = BooleanArray(end + 1)
        usable[end] = true
        for (start in end - 1 downTo 1) {
            for (stop in start + 1..minOf(end, start + longestSyllable)) {
                if (!usable[stop]) continue
                val code = raw.substring(start, stop)
                if (code in syllableIndex || stop == raw.length && code in completionIndex) {
                    usable[start] = true
                    break
                }
            }
        }
        return prefixes.lastOrNull { it <= end && usable[it] }
    }

    private fun lookupCode(raw: String): String {
        val code = raw.trimEnd('\'')
        return if ("''" in code) code.replace(repeatedSeparators, "'") else code
    }

    private fun mixedRecovery(raw: String): List<Pair<String, List<String>>> {
        if (!abbreviatedPinyin || raw.length !in 5..7 ||
            raw.first() !in "nm" || !raw.endsWith("eng") || '\'' in raw) return emptyList()
        val shortened = raw.dropLast(1)
        return readingIndex[shortened].orEmpty().filter { (reading, _) ->
            val parts = compoundSyllables[reading] ?: return@filter false
            parts[0].length > 1 && parts[0][0] == raw[0] && parts[1] == shortened.drop(1)
        }
    }

    private fun render(): EngineUpdate {
        val raw = input.toString()
        snapshot = EngineSnapshot(
            rawInput = raw,
            composition = segments.joinToString("") { it.choice.text } + raw.drop(consumedLength()),
            candidates = choices.drop(page * pageSize).take(pageSize).mapIndexed { index, choice ->
                Candidate("fallback:${page * pageSize + index}", choice.text, choice.reading, input = choice.reading)
            },
            hasPreviousPage = page > 0,
            hasNextPage = (page + 1) * pageSize < choices.size,
            canUndoSelection = segments.isNotEmpty(),
            canSelectSyllable = raw.isNotEmpty(),
            selection = if (cursorEditing && raw.isNotEmpty()) CompositionSelection(raw.length) else null,
        )
        return EngineUpdate(snapshot)
    }

    private data class Segment(val choice: Choice, val inputLength: Int)
    private data class Choice(val text: String, val reading: String, val consumed: Int, val next: Choice? = null)

    private companion object {
        const val MAX_INPUT = 128
        val repeatedSeparators = Regex("'{2,}")
        val phrases = mapOf(
            "a" to listOf("啊", "阿"), "ai" to listOf("爱", "哎", "唉"),
            "an" to listOf("安", "按", "案"), "ba" to listOf("吧", "八", "把"),
            "bei" to listOf("被", "北", "杯"), "bu" to listOf("不", "部", "步"),
            "chi" to listOf("吃", "持", "迟"), "de" to listOf("的", "得", "德"),
            "dui" to listOf("对", "队"), "en" to listOf("嗯"), "fang" to listOf("方", "放", "房"),
            "ge" to listOf("个", "各", "歌"), "gong" to listOf("公", "工", "共"),
            "hao" to listOf("好", "号", "浩"), "he" to listOf("和", "喝", "合"),
            "hen" to listOf("很", "恨"), "hui" to listOf("会", "回", "灰"),
            "ji" to listOf("机", "几", "及"), "jia" to listOf("家", "加", "假"),
            "jian" to listOf("见", "件", "间"), "jin" to listOf("进", "今", "近"),
            "ke" to listOf("可", "科", "客"), "lai" to listOf("来", "莱"),
            "le" to listOf("了", "乐"), "ma" to listOf("吗", "妈", "马"),
            "mei" to listOf("没", "每", "美"), "men" to listOf("们", "门"),
            "ming" to listOf("明", "名"), "ni" to listOf("你", "呢", "尼"),
            "ou" to listOf("欧", "偶"), "ping" to listOf("平", "评"),
            "qing" to listOf("请", "情", "清"), "ren" to listOf("人", "认", "任"),
            "shi" to listOf("是", "时", "事"),
            "shuo" to listOf("说", "硕"), "ta" to listOf("他", "她", "它"),
            "wo" to listOf("我", "握"), "xiang" to listOf("想", "向", "像"),
            "xie" to listOf("些", "写", "谢"), "yi" to listOf("一", "以", "已"),
            "you" to listOf("有", "又", "由"), "zai" to listOf("在", "再"),
            "zhe" to listOf("这", "着", "者"), "zhong" to listOf("中", "种", "重"),
            "nihao" to listOf("你好"), "nimen" to listOf("你们"), "ningmeng" to listOf("柠檬"), "xiexie" to listOf("谢谢"),
            "women" to listOf("我们"), "zhongguo" to listOf("中国"),
            "keyi" to listOf("可以"), "meiyou" to listOf("没有"),
            "zaijian" to listOf("再见"), "shijie" to listOf("世界"),
        )

        private val compoundSyllables = mapOf(
            "nihao" to listOf("ni", "hao"), "xiexie" to listOf("xie", "xie"),
            "nimen" to listOf("ni", "men"), "ningmeng" to listOf("ning", "meng"),
            "women" to listOf("wo", "men"), "zhongguo" to listOf("zhong", "guo"),
            "keyi" to listOf("ke", "yi"), "meiyou" to listOf("mei", "you"),
            "zaijian" to listOf("zai", "jian"), "shijie" to listOf("shi", "jie"),
        )

        private fun buildReadings(options: ChineseInputOptions): Map<String, List<Pair<String, List<String>>>> {
            return buildMap {
                for ((reading, values) in phrases) {
                    val entry = reading to values
                    val syllables = compoundSyllables[reading]?.toSet().orEmpty()
                    for (variant in FuzzyPinyinMatcher.variants(reading, options, syllables)) {
                        for (spelling in spellingCodes(variant, compoundSyllables[reading], options.effectiveDoublePinyinScheme)) {
                            val current = get(spelling).orEmpty()
                            if (entry !in current) put(spelling, if (variant == reading) listOf(entry) + current else current + entry)
                            if (options.keyboardLayout == ChineseKeyboardLayout.NINE_KEY) {
                                val numeric = spelling.map { if (it == '\'') it else NineKeyReadings.digitFor(it) }.joinToString("")
                                val numericEntries = get(numeric).orEmpty()
                                if (entry !in numericEntries) put(numeric, numericEntries + entry)
                            }
                        }
                    }
                    if (options.abbreviatedPinyin && options.keyboardLayout == ChineseKeyboardLayout.FULL &&
                        options.effectiveDoublePinyinScheme == DoublePinyinScheme.OFF) {
                        val parts = compoundSyllables[reading] ?: continue
                        for (code in shortCodes(parts, "") + shortCodes(parts, "'")) {
                            val current = get(code).orEmpty()
                            if (entry !in current) put(code, current + entry)
                        }
                    }
                }
            }
        }

        // The small fallback lexicon has single syllables and two-syllable phrases.
        // Fuzzy variants alter at most one syllable, so the untouched end fixes the boundary.
        private fun spellingCodes(variant: String, parts: List<String>?, scheme: DoublePinyinScheme): List<String> {
            fun encode(part: String) = if (scheme == DoublePinyinScheme.OFF) part else DoublePinyin.encode(part, scheme)
            if (parts == null) return listOfNotNull(encode(variant))
            val boundary = if (variant.endsWith(parts.last())) variant.length - parts.last().length else parts.first().length
            val first = encode(variant.take(boundary)) ?: return emptyList()
            val second = encode(variant.drop(boundary)) ?: return emptyList()
            return listOf(first + second, "$first'$second")
        }

        private fun shortCodes(parts: List<String>, separator: String): List<String> = parts.fold(listOf("")) { codes, part ->
            val forms = listOfNotNull(part, part.take(1), part.take(2).takeIf { it in setOf("zh", "ch", "sh") }).distinct()
            codes.flatMap { prefix -> forms.map { if (prefix.isEmpty()) it else prefix + separator + it } }
        }

        private fun buildCompletions(
            readings: Map<String, List<Pair<String, List<String>>>>,
        ): Map<String, List<Pair<String, List<String>>>> = buildMap {
            for ((variant, entries) in readings) for (length in 1..variant.length) {
                val prefix = variant.take(length)
                put(prefix, (get(prefix).orEmpty() + entries).distinctBy { it.first })
            }
        }
    }
}
