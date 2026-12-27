package dev.zeroinput.ime.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class AiTextBoundsTest {
    @Test fun negativeLimitsProduceEmptyText() {
        assertEquals("", "公开文本".takeWholeCodePoints(-1))
        assertEquals("", "公开文本".takeLastWholeCodePoints(-1))
    }

    @Test fun truncationDoesNotSplitSurrogatePairs() {
        val value = "A\uD83D\uDE00B"
        assertEquals("A", value.takeWholeCodePoints(2))
        assertEquals("\uD83D\uDE00B", value.takeLastWholeCodePoints(3))
    }
}
