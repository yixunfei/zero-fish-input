package dev.zeroinput.ime.ui

import org.junit.Assert.*
import org.junit.Test

class PanelSizePolicyTest {
    @Test fun stackedLookupKeepsOneResultRowWithoutGrowingPastItsBody() {
        assertEquals(80, PanelSizePolicy.lookupHeight(body = 272, keyboard = 208, resultRow = 80))
        assertEquals(80, PanelSizePolicy.lookupHeight(body = 224, keyboard = 192, resultRow = 80))
        assertEquals(224, PanelSizePolicy.lookupHeight(body = 432, keyboard = 208, resultRow = 80))
        assertEquals(64, PanelSizePolicy.lookupHeight(body = 128, keyboard = 208, resultRow = 80))
        assertEquals(0, PanelSizePolicy.lookupHeight(body = 0, keyboard = 208, resultRow = 80))
    }

    @Test fun minimumInputHeightFitsAShortDraftAndTallerCandidateRow() {
        val size = WorkPanelSize(detail = 80, minimumDetail = 48, draft = 24, row = 48, keyboard = 160)
        assertEquals(WorkPanelHeights(detail = 180, input = 72, keys = 108), size.fit(180, split = true))
    }

    @Test fun expandedPanelUsesAtLeastHalfOfTheCurrentWindow() {
        for (height in listOf(320, 600, 914, 1600)) {
            val body = PanelSizePolicy.bodyHeight(PanelExpansion.EXPANDED, height, 72, 260)
            assertTrue(body + 72 >= height / 2)
            assertTrue(body + 72 <= height)
        }
    }

    @Test fun fullscreenUsesAllAvailableSpaceAndCollapseRestoresTheCompactHeight() {
        assertEquals(842, PanelSizePolicy.bodyHeight(PanelExpansion.FULLSCREEN, 914, 72, 260))
        assertEquals(260, PanelSizePolicy.bodyHeight(PanelExpansion.COMPACT, 914, 72, 260))
        assertEquals(0, PanelSizePolicy.bodyHeight(PanelExpansion.FULLSCREEN, 48, 72, 260))
    }

    @Test fun shortSideBySidePanelTrimsDraftSpaceBeforeShrinkingKeyRows() {
        val size = WorkPanelSize(detail = 224, minimumDetail = 144, draft = 72, row = 48, keyboard = 144)
        assertEquals(264, size.preferredHeight(split = true))
        assertEquals(WorkPanelHeights(detail = 240, input = 96, keys = 144), size.fit(240, split = true))
        assertEquals(WorkPanelHeights(detail = 196, input = 96, keys = 100), size.fit(196, split = true))
    }

    @Test fun stackedPanelReservesRoomForCommandsAndTypingWithinTheSameBudget() {
        val size = WorkPanelSize(detail = 224, minimumDetail = 144, draft = 72, row = 48, keyboard = 208)
        assertEquals(552, size.preferredHeight(split = false))
        assertEquals(WorkPanelHeights(detail = 144, input = 96, keys = 160), size.fit(400, split = false))
        assertEquals(WorkPanelHeights(detail = 0, input = 0, keys = 0), size.fit(0, split = false))
    }
}
