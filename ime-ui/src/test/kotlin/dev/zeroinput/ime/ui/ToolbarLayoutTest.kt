package dev.zeroinput.ime.ui

import dev.zeroinput.ime.ui.ToolbarAction.*
import org.junit.Assert.*
import org.junit.Test

class ToolbarLayoutTest {
    @Test fun removingEverythingLeavesMoreAndSanitizesDuplicateOrMissingActions() {
        val layout = ToolbarLayout(listOf(EMOJI, EMOJI, AI), ToolbarAction.entries.toSet()).sanitized()
        assertEquals(listOf(EMOJI, AI), layout.order.take(2))
        assertEquals(ToolbarAction.entries.size, layout.order.size)
        assertEquals(ToolbarAction.entries.toSet(), layout.order.toSet())
        assertEquals(listOf(MORE), layout.order.filterNot { it in layout.hidden })
        assertEquals(layout, layout.sanitized())
    }

    @Test fun deferredAiIsLastAcrossDefaultAndCustomRowsWithoutOverwritingPreferences() {
        val custom = ToolbarLayout(listOf(AI, EMOJI, HANDWRITING), setOf(SHAPE, STEGO)).sanitized()
        for (layout in listOf(ToolbarLayout(), custom)) {
            val off = ToolbarOrders(layout, aiEnabled = false)
            val on = ToolbarOrders(layout, aiEnabled = true)
            fun rows(orders: ToolbarOrders) = listOf(orders.standard, orders.compact, orders.expanded)
            for ((disabled, enabled) in rows(off).zip(rows(on))) {
                assertEquals(AI, disabled.last())
                assertEquals(enabled - AI, disabled.dropLast(1))
                assertEquals(ToolbarAction.entries.size, disabled.size)
                assertEquals(ToolbarAction.entries.toSet(), disabled.toSet())
            }
            assertEquals(layout.order, on.standard)
        }
    }

    @Test fun explicitUserOrderSurvivesNarrowWidthsAndHiddenShortcutsLeadMore() {
        val layout = ToolbarLayout(listOf(HANDWRITING, EMOJI, MORE), setOf(SHAPE, CIPHER)).sanitized()
        val orders = ToolbarOrders(layout, aiEnabled = true)
        assertEquals(listOf(HANDWRITING, EMOJI, MORE), orders.compact.take(3))
        assertEquals(orders.standard, orders.compact)
        assertEquals(listOf(SHAPE, CIPHER), orders.expanded.take(2))
        assertTrue(ToolbarSpacing.entries.all { it.widthDp >= 48 })
    }
}
