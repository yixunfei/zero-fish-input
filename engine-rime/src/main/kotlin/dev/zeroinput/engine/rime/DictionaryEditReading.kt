package dev.zeroinput.engine.rime

import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.ChineseKeyboardLayout
import dev.zeroinput.engine.api.ChineseScript
import dev.zeroinput.engine.api.DoublePinyinScheme

/** Worker-side spelling and script conversion for encrypted dictionary overlays. */
object DictionaryEditReading {
    enum class Match { NONE, PARTIAL, EXACT }

    /** A whole code consumes each syllable in full without fuzzy or abbreviated substitutions. */
    fun match(reading: String, prefix: String, options: ChineseInputOptions): Match {
        if (!matches(reading, prefix, options)) return Match.NONE
        val code = prefix.replace(" ", "").replace("'", "").lowercase()
        if (options.keyboardLayout == ChineseKeyboardLayout.NINE_KEY) {
            // Choosing a syllable replaces just that digit range with its letters.
            val canonical = reading.replace(" ", "")
            if (canonical.length == code.length && code.indices.all { index ->
                val letter = canonical[index]
                code[index] == letter || letter in 'a'..'z' && code[index] == NineKeyReadings.digitFor(letter)
            }) return Match.EXACT
        } else if (code == fullCode(reading, options)) return Match.EXACT
        return Match.PARTIAL
    }

    /** Compact encoding of the complete, space-delimited dictionary reading in the active layout. */
    fun fullCode(reading: String, options: ChineseInputOptions): String? {
        val scheme = options.effectiveDoublePinyinScheme
        if (scheme != DoublePinyinScheme.OFF) return buildString {
            for (syllable in reading.split(' ')) append(DoublePinyin.encode(syllable, scheme) ?: return null)
        }
        val compact = reading.replace(" ", "")
        return if (options.keyboardLayout == ChineseKeyboardLayout.NINE_KEY) digits(compact) else compact
    }

    fun matches(reading: String, prefix: String, options: ChineseInputOptions): Boolean {
        if (reading.isEmpty()) return false
        val raw = prefix.replace(' ', '\'').trimStart('\'').lowercase()
        if (raw.isEmpty() || raw.length > 128) return false
        var positions = setOf(0)
        for (syllable in reading.split(' ')) {
            val codes = FuzzyPinyinMatcher.variants(syllable, options).flatMap { variant ->
                val code = if (options.effectiveDoublePinyinScheme == DoublePinyinScheme.OFF) variant
                    else DoublePinyin.encode(variant, options.effectiveDoublePinyinScheme) ?: return@flatMap emptyList()
                val spellings = if (options.abbreviatedPinyin) listOf(code, code.take(1),
                    code.take(2).takeIf { it in listOf("zh", "ch", "sh") }.orEmpty()).filter { it.isNotEmpty() }
                    else listOf(code)
                if (options.keyboardLayout == ChineseKeyboardLayout.NINE_KEY) spellings + spellings.map(::digits) else spellings
            }.distinct()
            val next = HashSet<Int>()
            for (start in positions) for (code in codes) {
                val remaining = raw.length - start
                if (remaining <= code.length && code.regionMatches(0, raw, start, remaining)) return true
                if (raw.startsWith(code, start)) {
                    var end = start + code.length
                    while (end < raw.length && raw[end] == '\'') end++
                    if (end == raw.length) return true
                    next += end
                }
            }
            positions = next
            if (positions.isEmpty()) return false
        }
        return raw.length in positions
    }

    fun displayText(text: String, script: ChineseScript): String = try {
        NativeRimeBridge.nativeConvertText(text, script == ChineseScript.SIMPLIFIED)
    } catch (_: IllegalStateException) { text } catch (_: UnsatisfiedLinkError) { text }

    private fun digits(text: String): String = buildString(text.length) {
        for (character in text) append(if (character in 'a'..'z') NineKeyReadings.digitFor(character) else character)
    }
}
