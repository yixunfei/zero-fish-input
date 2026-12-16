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

    private fun styledLength(value: Spanned, text: String, mayBeTruncated: Boolean): Int {
        // Only an editor-provided replacement is atomic. Brackets and formatting
        // alone do not authorize deleting a larger piece of ordinary text.
        val end = text.length
        val spans = value.getSpans(end - 1, end, ReplacementSpan::class.java)
        if (spans.size > LOOKBEHIND_LIMIT) return graphemeLength(text, mayBeTruncated)
        var earliest = end
        for (span in spans) {
            val start = value.getSpanStart(span)
            // Editors can return fewer units than requested, clipping even a short span.
            if (value.getSpanEnd(span) == end && start in 0 until earliest &&
                (start > 0 || !mayBeTruncated && end < LOOKBEHIND_LIMIT)) earliest = start
        }
        val boundary = if (earliest < end) {
            if (!isReplacementBoundary(text, earliest, mayBeTruncated)) return 0
            earliest
        } else end - graphemeLength(text, mayBeTruncated)
        // A trailing mark or overlapping icon can put this boundary inside an
        // earlier replacement. Neither cutting it nor expanding past it is safe.
        if (boundary == 0 || boundary == end - 1) return end - boundary
        val crossing = value.getSpans(boundary, boundary + 1, ReplacementSpan::class.java)
        if (crossing.size > LOOKBEHIND_LIMIT) return 0
        for (span in crossing) {
            if (value.getSpanStart(span) in 0 until boundary &&
                value.getSpanEnd(span) in (boundary + 1) until end) return 0
        }
        return end - boundary
    }

    private fun isReplacementBoundary(text: String, start: Int, mayBeTruncated: Boolean): Boolean {
        if (start == 0) return true
        if (text[start].isLowSurrogate()) return false
        val first = text.codePointAt(start)
        if (mayBeTruncated && isRegionalIndicator(first) && startsWithIndicatorRun(text, start)) return false
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        return iterator.isBoundary(start) && emojiStartAcross(text, start) == start
    }

    /** Snap a local draft tap to the same character boundary used by Backspace. */
    fun caretAtOrBefore(text: String, offset: Int): Int {
        require(offset in 0..text.length)
        if (offset == 0 || offset == text.length) return offset
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        val point = if (text[offset].isLowSurrogate() && text[offset - 1].isHighSurrogate()) offset - 1 else offset
        val boundary = if (iterator.isBoundary(point)) point else iterator.preceding(point)
        return alignEmojiStart(text, iterator, boundary)
    }

    private fun alignEmojiStart(text: String, iterator: BreakIterator, boundary: Int): Int {
        if (boundary <= 0) return 0
        val start = emojiStartAcross(text, boundary)
        // The bundled sequence may itself have a prefix grouped with it by ICU.
        return if (start == boundary || iterator.isBoundary(start)) start else iterator.preceding(start).coerceAtLeast(0)
    }

    // Older ICU can split joined or modified emoji. Match across the proposed
    // boundary even if a combining mark or a replacement label follows the emoji.
    private fun emojiStartAcross(text: String, boundary: Int): Int {
        if (text[boundary - 1] != '\u200D' && !continuesCluster(text.codePointAt(boundary))) return boundary
        val prefix = CharBuffer.wrap(text)
        val limit = minOf(text.length, boundary + EmojiCatalog.maximumEmojiUtf16Length - 1)
        var start = boundary
        var end = boundary
        while (end < limit) {
            end += Character.charCount(text.codePointAt(end))
            prefix.limit(end)
            start = minOf(start, end - EmojiCatalog.longestEmojiSuffixLength(prefix))
        }
        return start
    }

    private fun precedingLength(value: CharSequence, text: String, mayBeTruncated: Boolean): Int {
        if (text.isEmpty()) return 1
        if (value is Spanned) return styledLength(value, text, mayBeTruncated)
        return graphemeLength(text, mayBeTruncated)
    }

    private fun graphemeLength(text: String, mayBeTruncated: Boolean): Int {
        val last = text.last()
        // A non-ASCII Prepend character can join an ordinary digit or letter.
        if (last.code in 0x20..0x7e && (text.length < 2 || text[text.lastIndex - 1].code < 0x80)) return 1
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        val boundary = iterator.preceding(text.length).coerceAtLeast(0)
        // A clipped run has unknown flag parity. Keep the first indicator of
        // a possible pair and delete the last one with its trailing marks.
        if (mayBeTruncated && isRegionalIndicator(text.codePointAt(boundary))) {
            val second = boundary + 2
            if (second < text.length && isRegionalIndicator(text.codePointAt(second)) &&
                startsWithIndicatorRun(text, boundary)) return text.length - second
        }
        return text.length - alignEmojiStart(text, iterator, boundary)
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
