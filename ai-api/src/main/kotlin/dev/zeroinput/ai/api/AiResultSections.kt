package dev.zeroinput.ai.api

/** A bounded, plain-text section extracted from an AI response. */
data class AiResultSection(val index: Int, val text: String)

/** A fence may have at most three leading spaces. Tabs only count as trailing padding. */
object AiCodeFences {
    fun acceptsRun(indent: Int, marker: Char, length: Int, minimum: Int = 3): Boolean =
        indent in 0..3 && (marker == '`' || marker == '~') && length >= minimum

    fun isPadding(c: Char): Boolean = c == ' ' || c == '\t'
}

/** Splits common provider formatting without interpreting or executing markup. */
object AiResultSections {
    const val MAX_SECTIONS = 128

    fun split(value: String): List<AiResultSection> = spans(value).mapIndexed { index, range ->
        AiResultSection(index, value.substring(range))
    }

    /** Each selected span keeps its original whitespace and preceding section separator. */
    fun select(value: String, indices: List<Int>): String? {
        val sections = spans(value)
        val selected = indices.toSet()
        if (selected.isEmpty() || selected.any { it !in sections.indices }) return null
        if (selected.size == sections.size) return value
        return buildString {
            for (i in sections.indices) {
                if (i !in selected) continue
                val span = sections[i]
                if (isNotEmpty()) append(value, sections[i - 1].last + 1, span.first)
                append(value, span.first, span.last + 1)
            }
        }
    }

    private fun spans(value: String): List<IntRange> {
        require(value.length <= AiLimits.MAX_OUTPUT_CHARS) { "AI result is too large" }
        val sections = ArrayList<IntRange>()
        var start = 0
        var previousEnd = 0
        var blockStart = -1
        var fence: String? = null
        fun finishBlock(end: Int) {
            if (blockStart < 0) return
            if (sections.size < MAX_SECTIONS) sections.add(blockStart until end)
            else sections[sections.lastIndex] = sections.last().first until end
            blockStart = -1
        }
        val breaks = charArrayOf('\r', '\n')
        while (start < value.length) {
            val end = value.indexOfAny(breaks, start).let { if (it < 0) value.length else it }
            val line = value.substring(start, end)
            if (fence != null) {
                if (fenceRun(line, fence) != null) {
                    finishBlock(end)
                    fence = null
                }
            } else if (line.isBlank()) {
                finishBlock(previousEnd)
            } else {
                fence = fenceRun(line)
                val standalone = fence == null && isStandaloneSection(line)
                if (fence != null || standalone) finishBlock(previousEnd)
                if (blockStart < 0) blockStart = start
                if (standalone) finishBlock(end)
            }
            previousEnd = end
            start = end + 1
            if (value.getOrNull(end) == '\r' && value.getOrNull(start) == '\n') start++
        }
        finishBlock(previousEnd)
        return sections
    }

    private fun fenceRun(line: String, opening: String? = null): String? {
        val indent = line.indexOfFirst { it != ' ' }
        val marker = line.getOrNull(indent) ?: return null
        var end = indent + 1
        while (line.getOrNull(end) == marker) end++
        if (!AiCodeFences.acceptsRun(indent, marker, end - indent, opening?.length ?: 3)) return null
        if (opening != null) {
            if (marker != opening.first() || !line.drop(end).all(AiCodeFences::isPadding)) return null
            return opening
        }
        if (marker == '`' && line.indexOf('`', end) >= 0) return null
        return line.substring(indent, end)
    }

    private val heading = Regex("#{1,6}\\s+.*")
    private val listItem = Regex("(?:[-*+]\\s+|\\d{1,3}[.)]\\s+).*")

    private fun isStandaloneSection(line: String): Boolean {
        val value = line.trimStart()
        return heading.matches(value) || listItem.matches(value)
    }
}
