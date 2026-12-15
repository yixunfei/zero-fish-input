package dev.zeroinput.engine.rime

import java.util.TreeMap

/** Uses public dictionary syllables; segmentation and candidate ranking stay in Rime. */
internal class NineKeyReadings(syllables: List<String>) {
    private val codes = TreeMap<String, List<String>>()

    init {
        require(syllables.size in 1..1024)
        require(syllables.all { word -> word.length in 1..MAX_READING && word.all { it in 'a'..'z' } })
        codes.putAll(syllables.distinct().groupBy(::digits))
    }

    fun choices(raw: String, comments: Array<String>): List<String> {
        val span = numericSpan(raw) ?: return emptyList()
        val code = raw.substring(span)
        val available = LinkedHashSet<String>()
        for (size in 1..minOf(code.length, MAX_READING)) codes[code.take(size)]?.let(available::addAll)
        for ((key, values) in codes.tailMap(code)) {
            if (!key.startsWith(code) || available.size >= MAX_CHOICES) break
            available.addAll(values)
        }
        if (raw.length > MAX_INPUT - MAX_READING) {
            available.removeAll { replacementEnd(raw, span, it.length) == null }
        }
        if (available.isEmpty()) return emptyList()
        val syllableIndex = raw.take(span.first).count { it == '\'' }
        val ranked = comments.mapNotNull { comment -> comment.split(' ', '\'').filter(String::isNotBlank).getOrNull(syllableIndex) }
            .filter { it in available }
        return (ranked + available).distinct().take(MAX_CHOICES)
    }

    fun replace(raw: String, reading: String): String? {
        if (reading.length !in 1..MAX_READING || reading.any { it !in 'a'..'z' }) return null
        val span = numericSpan(raw) ?: return null
        val remaining = raw.substring(span)
        val encoded = digits(reading)
        if (reading !in codes[encoded].orEmpty()) return null
        if (!remaining.startsWith(encoded) && !encoded.startsWith(remaining)) return null
        val end = replacementEnd(raw, span, reading.length) ?: return null
        return raw.replaceRange(span.first, end, "$reading'")
    }

    private fun replacementEnd(raw: String, span: IntRange, length: Int): Int? {
        val digitEnd = minOf(span.first + length, span.last + 1)
        // Include a separator typed at this boundary so the replacement supplies it only once.
        val end = if (raw.getOrNull(digitEnd) == '\'') digitEnd + 1 else digitEnd
        val newLength = raw.length - (end - span.first) + length + 1
        return end.takeIf { newLength <= MAX_INPUT }
    }

    private fun numericSpan(raw: String): IntRange? {
        if (raw.length > MAX_INPUT) return null
        val start = raw.indexOfFirst { it in '2'..'9' }
        if (start < 0) return null
        val size = raw.drop(start).takeWhile { it in '2'..'9' }.length
        return start until start + size
    }

    private fun digits(value: String): String = value.map(::digitFor).joinToString("")

    companion object {
        private const val MAX_INPUT = 128
        private const val MAX_READING = 8
        private const val MAX_CHOICES = 32
        private const val digitMap = "22233344455566677778889999"

        internal fun digitFor(character: Char): Char {
            require(character in 'a'..'z')
            return digitMap[character - 'a']
        }
    }
}
