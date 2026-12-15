package dev.zeroinput.ime.input

import android.icu.text.BreakIterator
import android.text.Spanned
import android.text.style.ReplacementSpan
import dev.zeroinput.ime.ui.EmojiCatalog
import java.nio.CharBuffer
import java.util.Locale

/** Bounded cursor-local grapheme deletion; the bundled RGI trie covers newer emoji than system ICU. */
internal object UnicodeDeletionBoundary {
    const val LOOKBEHIND_LIMIT = 64
    private val possibleLabel = Regex("""(?:\[[^\[\]\r\n]{1,32}]|【[^【】\r\n]{1,32}】|<[^<>\r\n]{1,32}>|:[\p{L}\p{N}_+\-]{1,32}:|/:[^\s]{1,32})$""")

    data class EditorDeletion(val length: Int, val preferKey: Boolean)

    /** Null delegates one Delete gesture to the host, without a guessed fallback length. */
    fun editorDeletion(value: CharSequence?, cursor: Int?): EditorDeletion? {
        val size = value?.length ?: return null
        if (size !in 1..LOOKBEHIND_LIMIT || cursor != null && size > cursor) return null
        val text = value.toString()
        if (text.length != size || text.last().isHighSurrogate()) return null
        val length = precedingLength(value, text, mayBeTruncated = cursor != size)
        // A short read may start halfway through the character. A clipped prefix before
        // a complete trailing grapheme does not affect deletion of that grapheme.
        val start = size - length
        if (length !in 1..size || text[start].isLowSurrogate()) return null
        val missingBase = (start == 0 && cursor != size) || (start == 1 && text[0].isLowSurrogate())
        if (missingBase && continuesCluster(text.codePointAt(start))) return null
        if (cursor != size && followsClippedJoiner(text, start)) return null
        // Label syntax is a dispatch hint only. It never authorizes deleting the label.
        return EditorDeletion(length, length == 1 && possibleLabel.containsMatchIn(text))
    }

    // With the left pictograph missing, ICU can put a boundary immediately after
    // the joiner. A clipped surrogate, skin tone or variation selector is no base.
    private fun followsClippedJoiner(text: String, start: Int): Boolean {
        if (start == 0 || text[start - 1] != '\u200D') return false
        var index = if (text[0].isLowSurrogate()) 1 else 0
        while (index < start - 1) {
            val codePoint = text.codePointAt(index)
            if (!continuesCluster(codePoint)) return false
            index += Character.charCount(codePoint)
        }
        return true
    }

    private fun continuesCluster(codePoint: Int): Boolean {
        if (codePoint < 0x300) return false
        return when (Character.getType(codePoint)) {
            Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt() -> true
            else -> codePoint == 0x200D || codePoint in 0x1F3FB..0x1F3FF || codePoint in 0xE0020..0xE007F
        }
    }

    /** Zero means a replacement span has no safe deletion boundary. */
    fun precedingLength(value: CharSequence, mayBeTruncated: Boolean = false): Int =
        precedingLength(value, value.toString(), mayBeTruncated)

    private fun replacementLength(value: Spanned, end: Int, mayBeTruncated: Boolean): Int? {
        // Only an editor-provided replacement is atomic. Brackets and formatting
        // alone do not authorize deleting a larger piece of ordinary text.
        val spans = value.getSpans(end - 1, end, ReplacementSpan::class.java)
        if (spans.size > LOOKBEHIND_LIMIT) return null
        var earliest = end
        for (span in spans) {
            val start = value.getSpanStart(span)
            // Editors can return fewer units than requested, clipping even a short span.
            if (value.getSpanEnd(span) == end && start in 0 until earliest &&
                (start > 0 || !mayBeTruncated && end < LOOKBEHIND_LIMIT)) earliest = start
        }
        return if (earliest < end) end - earliest else null
    }

    private fun isReplacementBoundary(text: String, start: Int, mayBeTruncated: Boolean): Boolean {
        if (start == 0) return true
        if (text[start].isLowSurrogate()) return false
        val first = text.codePointAt(start)
        if (mayBeTruncated && isRegionalIndicator(first) && startsWithIndicatorRun(text, start)) return false
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        if (!iterator.isBoundary(start)) return false
        // Older ICU versions can split newer joined or skin-tone sequences. Check
        // possible emoji endings even when a label follows inside the same span.
        if (text[start - 1] == '\u200D' || continuesCluster(first)) {
            val prefix = CharBuffer.wrap(text)
            val limit = minOf(text.length, start + EmojiCatalog.maximumEmojiUtf16Length - 1)
            var end = start
            while (end < limit) {
                end += Character.charCount(text.codePointAt(end))
                prefix.limit(end)
                if (EmojiCatalog.longestEmojiSuffixLength(prefix) > end - start) return false
            }
        }
        return true
    }

    private fun precedingLength(value: CharSequence, text: String, mayBeTruncated: Boolean): Int {
        if (text.isEmpty()) return 1
        if (value is Spanned) replacementLength(value, text.length, mayBeTruncated)?.let {
            return if (isReplacementBoundary(text, text.length - it, mayBeTruncated)) it else 0
        }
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
            if (mayBeTruncated && startsWithIndicatorRun(text, text.length)) return 2
            return platformLength.coerceAtLeast(1)
        }
        val emojiLength = EmojiCatalog.longestEmojiSuffixLength(text)
        return maxOf(platformLength, emojiLength, 1).coerceAtMost(text.length)
    }

    private fun startsWithIndicatorRun(text: String, end: Int): Boolean {
        var index = if (text[0] in '\uDDE6'..'\uDDFF') 1 else 0
        while (index < end) {
            if (!isRegionalIndicator(text.codePointAt(index))) return false
            index += 2
        }
        return true
    }

    private fun isRegionalIndicator(codePoint: Int): Boolean = codePoint in 0x1F1E6..0x1F1FF
}
