package dev.zeroinput.ime.input

import android.icu.text.BreakIterator
import dev.zeroinput.ime.ui.EmojiCatalog
import java.util.Locale

/** Bounded cursor-local grapheme deletion; the bundled RGI trie covers newer emoji than system ICU. */
internal object UnicodeDeletionBoundary {
    const val LOOKBEHIND_LIMIT = 64
    private val possibleLabel = Regex("""(?:\[[^\[\]\r\n]{1,32}]|【[^【】\r\n]{1,32}】|<[^<>\r\n]{1,32}>|:[\p{L}\p{N}_+\-]{1,32}:|/:[^\s]{1,32})$""")

    // This is only a dispatch hint, never permission to erase the matched text.
    // The host owns its custom label syntax and decides what a Delete key does.
    fun prefersEditorDelete(text: CharSequence): Boolean =
        possibleLabel.containsMatchIn(text.takeLast(LOOKBEHIND_LIMIT))

    fun precedingLength(value: CharSequence, mayBeTruncated: Boolean = false): Int {
        // Only an editor-provided replacement is atomic. Brackets and formatting
        // alone do not authorize deleting a larger piece of ordinary text.
        if (value is android.text.Spanned && value.isNotEmpty()) {
            val length = value.getSpans(value.length - 1, value.length, android.text.style.ReplacementSpan::class.java)
                .filter {
                    val start = value.getSpanStart(it)
                    // Editors can return fewer units than requested, clipping even a short span.
                    value.getSpanEnd(it) == value.length && start in 0 until value.length &&
                        (start > 0 || !mayBeTruncated && value.length < LOOKBEHIND_LIMIT)
                }
                .maxOfOrNull { value.length - value.getSpanStart(it) }
            if (length != null) return length
        }
        val text = value.toString()
        if (text.isEmpty()) return 1
        val last = text.last()
        if (last.code in 0x20..0x7e && (text.length < 2 || text[text.lastIndex - 1] != '\r')) return 1
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        val boundary = iterator.preceding(text.length)
        val platformLength = if (boundary == BreakIterator.DONE) text.length else text.length - boundary
        // Regional indicators pair from the start of their run. A catalog suffix
        // can otherwise pair the last unpaired indicator with half of the prior flag.
        if (isRegionalIndicator(text.codePointBefore(text.length))) {
            // The host can end the window inside a run or inside its first surrogate pair.
            // In that case at most one code point can be removed without risking the previous flag.
            val start = if (text[0] in '\uDDE6'..'\uDDFF') 1 else 0
            if (mayBeTruncated && text.codePoints().skip(start.toLong()).allMatch(::isRegionalIndicator)) return 2
            return platformLength.coerceAtLeast(1)
        }
        val emojiLength = EmojiCatalog.longestEmojiSuffixLength(text)
        return maxOf(platformLength, emojiLength, 1).coerceAtMost(text.length)
    }

    private fun isRegionalIndicator(codePoint: Int): Boolean = codePoint in 0x1F1E6..0x1F1FF
}
