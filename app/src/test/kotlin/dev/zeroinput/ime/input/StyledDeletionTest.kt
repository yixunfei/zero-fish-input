package dev.zeroinput.ime.input

import android.graphics.Canvas
import android.graphics.Paint
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ReplacementSpan
import android.text.style.StyleSpan
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StyledDeletionTest {
    @Test fun draftDeletionUsesIndexedReadsWithoutCopyingThePrefix() {
        val text = StringBuilder("a".repeat(4096)).append("👩🏽‍💻").append("\u0301".repeat(80))
        val prefix = object : CharSequence {
            override val length get() = text.length
            override fun get(index: Int) = text[index]
            override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
                error("Unexpected draft slice")
            override fun toString(): String = error("Unexpected draft copy")
        }
        assertEquals(text.length - 4096, UnicodeDeletionBoundary.precedingLength(prefix))
        assertEquals(4096, UnicodeDeletionBoundary.caretAtOrBefore(prefix, text.length - 1))
        assertEquals(text.length, UnicodeDeletionBoundary.caretAfterEdit(prefix, text.length - 1))
        text.setLength(4096)
        text.append("🇨🇳🇨")
        assertEquals(2, UnicodeDeletionBoundary.precedingLength(prefix))
        text.setLength(4100)
        assertEquals(4, UnicodeDeletionBoundary.precedingLength(prefix))
    }

    @Test fun trailingMarksCannotExposePartOfAnEarlierReplacement() {
        for (suffix in listOf("\u0301", "\uFE0F", "\u0301\u0308")) {
            val text = SpannableString("a[笑]$suffix")
            text.setSpan(icon(), 1, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            assertEquals(null, UnicodeDeletionBoundary.editorDeletion(text, text.length))
        }
    }

    @Test fun aTrailingReplacementCannotCutThroughAnOverlappingIcon() {
        val text = SpannableString("abcdef")
        text.setSpan(icon(), 1, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        text.setSpan(icon(), 3, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assertEquals(null, UnicodeDeletionBoundary.editorDeletion(text, text.length))
    }

    @Test fun adjacentOrContainedIconsLeaveTheWholeTrailingUnitDeletable() {
        val text = SpannableString("a[笑]e\u0301")
        text.setSpan(icon(), 1, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assertEquals(2, UnicodeDeletionBoundary.editorDeletion(text, text.length)?.length)
        text.setSpan(icon(), 4, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assertEquals(2, UnicodeDeletionBoundary.editorDeletion(text, text.length)?.length)
        text.setSpan(icon(), 1, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assertEquals(5, UnicodeDeletionBoundary.editorDeletion(text, text.length)?.length)
    }

    @Test fun replacementCannotStartInsideAGraphemeEvenWhenItCoversMoreText() {
        for ((left, right) in listOf("e" to "\u0301", "👍" to "🏽", "👩‍" to "🚀",
            "❤" to "\uFE0F", "1" to "\u20E3", "🇨" to "🇳", "\r" to "\n")) {
            for (tail in listOf("", "[笑]")) {
                val prefix = "前$left"
                val text = SpannableString(prefix + right + tail)
                text.setSpan(icon(), prefix.length, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                assertEquals(null, UnicodeDeletionBoundary.editorDeletion(text, text.length))
            }
        }
    }

    @Test fun completeReplacementCanFollowAnotherEmojiOrACompleteFlag() {
        for ((prefix, label) in listOf("前👩‍🚀" to "👍🏽", "前🇨🇳" to "🇨🇳", "e\u0301" to "[笑]")) {
            val text = SpannableString(prefix + label)
            text.setSpan(icon(), prefix.length, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            assertEquals(label.length, UnicodeDeletionBoundary.editorDeletion(text, text.length)?.length)
        }
    }

    @Test fun truncatedFlagRunDoesNotEstablishAReplacementBoundary() {
        val text = SpannableString("🇨🇳🇨🇳")
        text.setSpan(icon(), 4, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assertEquals(null, UnicodeDeletionBoundary.editorDeletion(text, text.length + 2))
        assertEquals(null, UnicodeDeletionBoundary.editorDeletion(text, null))
        assertEquals(4, UnicodeDeletionBoundary.editorDeletion(text, text.length)?.length)
    }

    @Test fun unrelatedIconsCannotHideACompleteLabelAtTheCursor() {
        val text = SpannableString("ab[笑]")
        repeat(UnicodeDeletionBoundary.LOOKBEHIND_LIMIT + 1) {
            text.setSpan(icon(), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        text.setSpan(icon(), 2, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assertEquals(3, UnicodeDeletionBoundary.editorDeletion(text, text.length)?.length)
    }

    @Test fun aCrowdedStartBoundaryCannotAuthorizeCuttingEarlierIcons() {
        val text = SpannableString("a[笑]\u0301")
        repeat(UnicodeDeletionBoundary.LOOKBEHIND_LIMIT + 1) {
            text.setSpan(icon(), 1, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        assertEquals(null, UnicodeDeletionBoundary.editorDeletion(text, text.length))
    }

    @Test fun overlappingReplacementsCannotForceAnUnboundedScanOrSplitAnEmoji() {
        val text = SpannableString("a🙂")
        repeat(UnicodeDeletionBoundary.LOOKBEHIND_LIMIT + 1) {
            text.setSpan(icon(), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        assertEquals(2, UnicodeDeletionBoundary.editorDeletion(text, text.length)?.length)
        val split = SpannableString("a🙂")
        split.setSpan(icon(), 2, split.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assertEquals(null, UnicodeDeletionBoundary.editorDeletion(split, split.length))
    }

    @Test fun deletesCompleteReplacementAtCursorButNotOrdinaryBracketedText() {
        val text = SpannableString("a[微笑]")
        text.setSpan(icon(), 1, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assertEquals(4, UnicodeDeletionBoundary.precedingLength(text))
        assertEquals(1, UnicodeDeletionBoundary.precedingLength("a[微笑]"))
    }

    @Test fun doesNotExpandFormattingOrReplacementThatMayBeClipped() {
        val text = SpannableString("x".repeat(UnicodeDeletionBoundary.LOOKBEHIND_LIMIT))
        text.setSpan(icon(), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assertEquals(1, UnicodeDeletionBoundary.precedingLength(text))
        val styled = SpannableString("a[微笑]")
        styled.setSpan(StyleSpan(android.graphics.Typeface.BOLD), 1, styled.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assertEquals(1, UnicodeDeletionBoundary.precedingLength(styled))
    }

    @Test fun deletesACompleteReplacementStartingAtZeroInAShortWindow() {
        val text = SpannableString("[微笑]")
        text.setSpan(icon(), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assertEquals(text.length, UnicodeDeletionBoundary.precedingLength(text))
    }

    @Test fun aShortWindowCanStillStartInsideAReplacementSpan() {
        val text = SpannableString("abcd")
        text.setSpan(icon(), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assertEquals(1, UnicodeDeletionBoundary.precedingLength(text, mayBeTruncated = true))
        val complete = SpannableString("xabcd")
        complete.setSpan(icon(), 1, complete.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assertEquals(4, UnicodeDeletionBoundary.precedingLength(complete, mayBeTruncated = true))
    }

    private fun icon() = object : ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?) = 20
        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int,
            y: Int, bottom: Int, paint: Paint) = Unit
    }
}
