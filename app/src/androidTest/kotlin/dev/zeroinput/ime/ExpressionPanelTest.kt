package dev.zeroinput.ime

import android.content.res.Configuration
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.ui.EmojiCategory
import dev.zeroinput.ime.ui.EmojiCatalog
import dev.zeroinput.ime.ui.EmojiEntry
import dev.zeroinput.ime.ui.EmojiPanelView
import dev.zeroinput.ime.ui.KaomojiGroup
import dev.zeroinput.ime.ui.PersonalExpressionsUi
import dev.zeroinput.ime.ui.ZeroInputView
import java.io.File
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
class ExpressionPanelTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before fun awaitPublicCatalogPreparation() {
        val latch = CountDownLatch(1)
        var ready = false
        lateinit var handle: Closeable
        onMain { handle = EmojiCatalog.prepare(instrumentation.targetContext) { ready = it; latch.countDown() } }
        try {
            assertTrue(latch.await(15, TimeUnit.SECONDS))
            assertTrue(ready)
        } finally { handle.close() }
    }

    @Test fun kaomojiSubtagsAndLongEntriesFitNarrowWideAndDarkPanels() = onMain {
        for (night in listOf(false, true)) for (width in listOf(320, 411, 800)) {
            val panel = EmojiPanelView(context(night, width))
            panel.renderPersonal(true, PersonalExpressionsUi(), emptyList())
            measure(panel, width, 260)
            click(panel, UiR.string.expression_kaomoji)
            measure(panel, width, 260)
            click(panel, UiR.string.expression_surprised)
            measure(panel, width, 260)
            assertTrue(visible(panel).filterIsInstance<TextView>().any { it.text.toString() == "⊙_⊙" })
            verifyCells(panel)
            val custom = EmojiEntry("( ^_^ )".repeat(16), EmojiCategory.CUSTOM, "fixture", KaomojiGroup.HAPPY, "fixture", "Public fixture")
            panel.renderPersonal(true, PersonalExpressionsUi(listOf(custom)), emptyList())
            click(panel, UiR.string.expression_custom)
            measure(panel, width, 260)
            verifyCells(panel)
            if (width == 320) save(panel, "expressions-${if (night) "dark" else "light"}.png")
        }
    }

    @Test fun emptyKaomojiGroupDistinguishesBrowsingFromSearchAndRecents() = withKaomojiPanel { panel ->
        onMain {
            click(panel, UiR.string.expression_other)
            assertTrue(displays(panel, UiR.string.expression_empty_group))
            assertFalse(displays(panel, UiR.string.expression_no_recent))
            click(panel, UiR.string.expression_search)
            panel.renderQuery("kaixin")
        }
        await { displays(panel, UiR.string.expression_no_results) }
        onMain {
            click(panel, UiR.string.expression_close_search)
            click(panel, UiR.string.expression_recent)
            assertEquals(1, visible(panel).filterIsInstance<RecyclerView>().single().adapter?.itemCount)
            panel.renderPersonal(true, PersonalExpressionsUi(), emptyList())
            assertTrue(displays(panel, UiR.string.expression_no_recent))
        }
    }

    @Test fun resizingBelowTheGroupRowClearsItsFilterAndRefreshesTheSameQuery() = withKaomojiPanel { panel ->
        fun resize(width: Int, height: Int) {
            panel.layoutParams = FrameLayout.LayoutParams(dp(panel, width), dp(panel, height))
        }
        fun group(id: Int) = visible(panel).singleOrNull { it.contentDescription == panel.context.getString(id) }
        fun happyVisible() = (firstCell(panel) as? TextView)?.let { it.isEnabled && it.text.toString() == "^_^" } == true
        onMain {
            click(panel, UiR.string.expression_surprised)
            click(panel, UiR.string.expression_search)
            panel.renderQuery("kaixin")
        }
        await { displays(panel, UiR.string.expression_no_results) }
        onMain {
            assertTrue(group(UiR.string.expression_surprised)?.isSelected == true)
            resize(480, 207)
        }
        await { group(UiR.string.expression_surprised) == null && happyVisible() }
        onMain { resize(320, 208) }
        await { group(UiR.string.expression_all)?.isSelected == true && happyVisible() }
        onMain { assertTrue(visible(panel).filterIsInstance<TextView>().any { it.text.toString() == "kaixin" }) }
    }

    private fun displays(panel: View, id: Int) =
        visible(panel).filterIsInstance<TextView>().any { it.text.toString() == panel.context.getString(id) }

    @Test fun favoriteArtworkKeepsTheEndMarkerVisibleInBothDirections() = withKaomojiPanel { panel ->
        onMain {
            panel.renderPersonal(true, PersonalExpressionsUi(favorites = setOf("🟥")), emptyList())
            click(panel, UiR.string.expression_favorites)
        }
        await { (firstCell(panel) as? TextView)?.let { it.isActivated && it.text.isEmpty() } == true }
        onMain {
            val cell = firstCell(panel) as TextView
            val star = checkNotNull(cell.compoundDrawablesRelative[2])
            // Use the real marker's dimensions but give every pixel a deterministic test color.
            val marker = ColorDrawable(Color.GREEN).apply { bounds = star.bounds }
            for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
                cell.layoutDirection = direction
                cell.setCompoundDrawablesRelative(null, null, marker, null)
                for (width in listOf(48, 80)) {
                    measure(cell, width, 48)
                    val image = Bitmap.createBitmap(cell.width, cell.height, Bitmap.Config.ARGB_8888)
                    try {
                        cell.draw(Canvas(image))
                        val center = image.getPixel(cell.width / 2, cell.height / 2)
                        assertTrue(Color.red(center) > Color.green(center))
                        val x = if (direction == View.LAYOUT_DIRECTION_RTL) cell.compoundPaddingLeft - marker.bounds.width() / 2
                            else cell.width - cell.compoundPaddingRight + marker.bounds.width() / 2
                        assertEquals(Color.GREEN, image.getPixel(x, cell.height / 2))
                    } finally { image.recycle() }
                }
            }
        }
    }

    private fun withKaomojiPanel(action: (EmojiPanelView) -> Unit) {
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
        lateinit var panel: EmojiPanelView
        try {
            onMain {
                activity.keyboard.release()
                panel = EmojiPanelView(context(false, 320))
                activity.setContentView(FrameLayout(activity).apply {
                    addView(panel, FrameLayout.LayoutParams(dp(panel, 320), dp(panel, 208)))
                })
                panel.renderPersonal(true, PersonalExpressionsUi(), listOf("😀"))
                click(panel, UiR.string.expression_kaomoji)
            }
            await { firstCell(panel)?.isEnabled == true }
            action(panel)
        } finally { onMain { activity.finish() } }
    }

    @Test fun sessionResetDuringSearchTapCannotOpenSearchInTheNextSession() = onMain {
        val panel = EmojiPanelView(context(false, 320))
        val visibility = mutableListOf<Boolean>()
        panel.onSearchModeChanged = { visibility += it }
        panel.onUserInteraction = { panel.clearSession() }
        click(panel, UiR.string.expression_search)
        assertFalse(panel.isSearchActive)
        click(panel, UiR.string.expression_search_input)
        assertFalse(panel.isSearchActive)
        panel.onUserInteraction = {}
        click(panel, UiR.string.expression_search)
        assertTrue(panel.isSearchActive)
        panel.onUserInteraction = { panel.clearSession() }
        click(panel, UiR.string.expression_close_search)
        assertFalse(panel.isSearchActive)
        assertEquals(listOf(false, false, true, false), visibility)
    }

    @Test fun sessionResetDuringInteractionRetiresCategoryAndManagementRequests() = onMain {
        val panel = EmojiPanelView(context(false, 320))
        var requests = 0
        panel.onManageRequested = { requests++ }
        panel.renderPersonal(true, PersonalExpressionsUi(), emptyList())
        panel.onUserInteraction = {
            panel.clearSession()
            panel.renderPersonal(true, PersonalExpressionsUi(), emptyList())
        }
        click(panel, UiR.string.expression_manage)
        assertEquals(0, requests)
        click(panel, UiR.string.expression_people)
        val people = visible(panel).single { it.contentDescription == panel.context.getString(UiR.string.expression_people) }
        assertFalse(people.isSelected)
        panel.onUserInteraction = {}
        people.performClick()
        assertTrue(people.isSelected)
        click(panel, UiR.string.expression_manage)
        assertEquals(1, requests)
    }

    @Test fun publicCellCannotCommitAcrossSessionResetEvenWhenTheGridLooksIdentical() = onMain {
        val panel = EmojiPanelView(context(false, 320))
        var selections = 0
        panel.onEmojiSelected = { selections++ }
        measure(panel, 320, 260)
        panel.onUserInteraction = { panel.clearSession() }
        checkNotNull(firstCell(panel)).performClick()
        assertEquals(0, selections)
        panel.onUserInteraction = {}
        measure(panel, 320, 260)
        checkNotNull(firstCell(panel)).performClick()
        assertEquals(1, selections)
    }

    @Test fun revokedPrivateCellsAreClearedAndCannotBeSelectedThroughOldViews() = onMain {
        val panel = EmojiPanelView(context(false, 320))
        val custom = EmojiEntry("(public-fixture)", EmojiCategory.CUSTOM, "fixture", KaomojiGroup.HAPPY, "fixture", "Public")
        var selected = false
        panel.onEmojiSelected = { selected = true }
        panel.renderPersonal(true, PersonalExpressionsUi(listOf(custom), setOf(custom.value)), listOf(custom.value))
        measure(panel, 320, 260)
        click(panel, UiR.string.expression_custom)
        measure(panel, 320, 260)
        val old = visible(panel).filterIsInstance<TextView>().single { it.text.toString() == custom.value }
        panel.renderPersonal(false, PersonalExpressionsUi(), emptyList())
        assertEquals("", old.text.toString())
        old.performClick()
        assertFalse(selected)
        measure(panel, 320, 260)
        assertTrue(visible(panel).filterIsInstance<TextView>().any { it.text.toString() == panel.context.getString(UiR.string.expression_private) })
    }

    @Test fun reusedCellRejectsAGestureStartedBeforeTheListChanged() = onMain {
        val panel = EmojiPanelView(context(false, 320))
        var selected = false
        panel.onEmojiSelected = { selected = true }
        measure(panel, 320, 260)
        val grid = visible(panel).filterIsInstance<RecyclerView>().single()
        val holder = checkNotNull(grid.findViewHolderForAdapterPosition(0))
        val cell = holder.itemView
        val time = SystemClock.uptimeMillis()
        MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, 16f, 16f, 0).also {
            cell.dispatchTouchEvent(it)
            it.recycle()
        }
        click(panel, UiR.string.expression_people)
        @Suppress("UNCHECKED_CAST")
        (grid.adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>).bindViewHolder(holder, 0)
        assertFalse(cell.performLongClick())
        cell.performClick()
        assertFalse(selected)
    }

    @Test fun samePositionRebindDuringPrivacyReviewCannotSubmitTheOldTap() = onMain {
        val panel = EmojiPanelView(context(false, 320))
        var selections = 0
        panel.onEmojiSelected = { selections++ }
        measure(panel, 320, 260)
        val grid = visible(panel).filterIsInstance<RecyclerView>().single()
        val holder = checkNotNull(grid.findViewHolderForAdapterPosition(0))
        val other = checkNotNull(grid.findViewHolderForAdapterPosition(1))
        @Suppress("UNCHECKED_CAST")
        val adapter = grid.adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>
        panel.onUserInteraction = { adapter.onBindViewHolder(holder, 0) }
        assertTrue(holder.itemView.performClick())
        assertEquals(0, selections)
        panel.onUserInteraction = { adapter.onBindViewHolder(other, 1) }
        assertTrue(holder.itemView.performClick())
        assertEquals(1, selections)
    }

    @Test fun recyclingACellWithinTheSameListRetiresThePreviousPress() = onMain {
        val panel = EmojiPanelView(context(false, 320))
        var selections = 0
        panel.onEmojiSelected = { selections++ }
        measure(panel, 320, 260)
        val grid = visible(panel).filterIsInstance<RecyclerView>().single()
        val holder = checkNotNull(grid.findViewHolderForAdapterPosition(0))
        @Suppress("UNCHECKED_CAST")
        val adapter = grid.adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>
        val cell = holder.itemView
        val time = SystemClock.uptimeMillis()
        touch(cell, time, MotionEvent.ACTION_DOWN)
        adapter.onViewRecycled(holder)
        adapter.bindViewHolder(holder, 0)
        assertFalse(cell.performLongClick())
        cell.performClick()
        assertEquals(0, selections)
        touch(cell, time, MotionEvent.ACTION_CANCEL)
        assertTrue(cell.performClick())
        assertEquals(1, selections)
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledLiftCannotSelectAnExpression() = withEmojiKeyboard { keyboard ->
        var selections = 0
        onMain {
            keyboard.onEmojiSelected = { selections++ }
            val panel = visible(keyboard).filterIsInstance<EmojiPanelView>().single()
            val cell = checkNotNull(firstCell(panel))
            touch(cell, SystemClock.uptimeMillis(), MotionEvent.ACTION_DOWN)
            cell.dispatchCancelledLift()
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertEquals(0, selections)
            tapFirstEmoji(keyboard)
        }
        instrumentation.waitForIdleSync()
        onMain { assertEquals(1, selections) }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun interruptedSwipeCannotSwitchEmojiCategories() = withEmojiKeyboard { keyboard ->
        onMain {
            val panel = visible(keyboard).filterIsInstance<EmojiPanelView>().single()
            val grid = visible(panel).filterIsInstance<RecyclerView>().single()
            val browser = grid.parent as ViewGroup
            fun selected() = visible(panel).filter { it.isSelected }.map { it.contentDescription }
            val initial = selected()
            fun swipe(end: String) {
                val time = SystemClock.uptimeMillis()
                val y = browser.height / 2f
                val x = browser.width * 0.2f
                fun send(action: Int, position: Float) {
                    val event = MotionEvent.obtain(time, time, action, position, y, 0)
                    try { browser.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                send(MotionEvent.ACTION_DOWN, browser.width - x)
                send(MotionEvent.ACTION_MOVE, x)
                when (end) {
                    "flag" -> { browser.dispatchCancelledLift(x, y); return }
                    "cancel" -> browser.cancelPendingInputEvents()
                    "focus" -> {
                        browser.dispatchWindowFocusChanged(false)
                        browser.dispatchWindowFocusChanged(true)
                    }
                }
                send(MotionEvent.ACTION_UP, x)
            }
            for (reason in listOf("flag", "cancel", "focus")) {
                swipe(reason)
                assertEquals(reason, initial, selected())
            }
            swipe("complete")
            assertNotEquals(initial, selected())
        }
    }

    @Test fun switchingPanelsCancelsPostedEmojiClickEvenWhenImmediatelyReopened() = withEmojiKeyboard { keyboard ->
        var selections = 0
        onMain {
            keyboard.onEmojiSelected = { selections++ }
            tapFirstEmoji(keyboard)
            assertEquals(0, selections)
            keyboard.returnToKeyboard()
            click(keyboard, UiR.string.expression_smileys)
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertEquals(0, selections)
            tapFirstEmoji(keyboard)
        }
        instrumentation.waitForIdleSync()
        onMain { assertEquals(1, selections) }
    }

    @Test fun leavingThePanelRetiresThePendingSearchButtonTap() = withEmojiKeyboard { keyboard ->
        onMain {
            val label = keyboard.context.getString(UiR.string.expression_search)
            tap(visible(keyboard).first { it.contentDescription?.toString() == label })
            assertFalse(keyboard.isSearchEditing)
            keyboard.returnToKeyboard()
            click(keyboard, UiR.string.expression_smileys)
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertFalse(keyboard.isSearchEditing)
            click(keyboard, UiR.string.expression_search)
            assertTrue(keyboard.isSearchEditing)
        }
    }

    @Test fun pendingSearchBlocksOldSelectionsAndMenusEvenWhenTheResultIsIdentical() = withEmojiKeyboard { keyboard ->
        val panel = openCustomSearch(keyboard)
        var selections = 0
        var interactions = 0
        onMain {
            panel.onEmojiSelected = { selections++ }
            panel.onUserInteraction = { interactions++ }
            val old = checkNotNull(firstCell(panel))
            panel.renderQuery("fixture")
            old.performClick()
            assertEquals(0, selections)
            old.performAccessibilityAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK.id, null)
            old.performLongClick()
            assertEquals(0, interactions)
            assertFalse(old.isEnabled)
        }
        await { firstCell(panel)?.isEnabled == true }
        onMain {
            assertTrue(checkNotNull(firstCell(panel)).performClick())
            assertEquals(1, selections)
        }
    }

    @Test fun recordingAnEmojiDoesNotInterruptRepeatedTapsOnTheSameSearch() = withEmojiKeyboard { keyboard ->
        lateinit var panel: EmojiPanelView
        val selected = mutableListOf<EmojiEntry>()
        onMain {
            keyboard.renderExpressions(true, PersonalExpressionsUi(), emptyList())
            keyboard.onEmojiSelected = { selected += it }
            panel = visible(keyboard).filterIsInstance<EmojiPanelView>().single()
            click(panel, UiR.string.expression_search)
            panel.renderQuery("smile")
        }
        await { firstCell(panel)?.isEnabled == true }
        onMain {
            val cell = checkNotNull(firstCell(panel))
            assertTrue(cell.performClick())
            val first = selected.single()
            tap(cell)
            // The IME publishes its cached panel, then the updated history after writing.
            keyboard.renderExpressions(true, PersonalExpressionsUi(), emptyList())
            assertTrue("An unchanged snapshot must keep results enabled", cell.isEnabled)
            keyboard.renderExpressions(true, PersonalExpressionsUi(), listOf(first.value))
            assertTrue("Only Recent depends on history", cell.isEnabled)
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertEquals(2, selected.size)
            assertEquals(selected.first(), selected.last())
            click(panel, UiR.string.expression_recent)
        }
        await { firstCell(panel)?.isEnabled == true }
        onMain {
            val cell = checkNotNull(firstCell(panel))
            assertEquals(1, visible(panel).filterIsInstance<RecyclerView>().single().adapter?.itemCount)
            tap(cell)
            keyboard.renderExpressions(true, PersonalExpressionsUi(), emptyList())
            assertFalse(cell.isEnabled)
        }
        await { visible(panel).filterIsInstance<RecyclerView>().single().adapter?.itemCount == 0 }
        onMain { assertEquals(2, selected.size) }
    }

    @Test fun removingPersonalDataDuringSearchRetiresThePostedSelection() = withEmojiKeyboard { keyboard ->
        val panel = openCustomSearch(keyboard)
        var selections = 0
        onMain {
            keyboard.onEmojiSelected = { selections++ }
            panel.renderQuery("fixture")
        }
        await { firstCell(panel)?.isEnabled == true }
        onMain {
            val cell = checkNotNull(firstCell(panel)) as TextView
            tap(cell)
            keyboard.renderExpressions(false, PersonalExpressionsUi(), emptyList())
            assertTrue(cell.text.isEmpty())
            assertNull(cell.contentDescription)
        }
        instrumentation.waitForIdleSync()
        onMain { assertEquals(0, selections) }
    }

    @Test fun clearingRecentScrubsSearchRowsBeforeTheWorkerCanReply() = checkRecentClear(switchCategory = false)

    @Test fun clearingRecentScrubsItsRowsWhileAnotherCategoryLoads() = checkRecentClear(switchCategory = true)

    private fun checkRecentClear(switchCategory: Boolean) = withEmojiKeyboard { keyboard ->
        val custom = EmojiEntry("(fixture)", EmojiCategory.CUSTOM, "fixture ni", customId = "public")
        val library = PersonalExpressionsUi(custom = listOf(custom), favorites = setOf(custom.value))
        val panel = openCustomSearch(keyboard, library)
        var selections = 0
        onMain {
            keyboard.onEmojiSelected = { selections++ }
            click(panel, UiR.string.expression_recent)
            panel.renderQuery("fixture")
        }
        await { firstCell(panel)?.isEnabled == true }
        onMain {
            val cell = checkNotNull(firstCell(panel)) as TextView
            assertEquals(custom.value, cell.text.toString())
            assertNotNull(cell.contentDescription)
            assertTrue(cell.isActivated)
            assertNotNull(cell.compoundDrawablesRelative[2])
            tap(cell)
            if (switchCategory) click(panel, UiR.string.expression_custom)
            keyboard.renderExpressions(true, library, emptyList())
            assertTrue(cell.text.isEmpty())
            assertNull(cell.contentDescription)
            assertFalse(cell.isActivated)
            assertFalse(cell.isEnabled)
            assertNull(cell.compoundDrawablesRelative[2])
            assertEquals(0, visible(panel).filterIsInstance<RecyclerView>().single().adapter?.itemCount)
            cell.performClick()
        }
        instrumentation.waitForIdleSync()
        onMain { assertEquals(0, selections) }
        if (!switchCategory) onMain { click(panel, UiR.string.expression_custom) }
        await { firstCell(panel)?.isEnabled == true }
        onMain {
            val current = checkNotNull(firstCell(panel)) as TextView
            assertEquals(custom.value, current.text.toString())
            assertTrue(current.isActivated)
            assertTrue(current.performClick())
            assertEquals(1, selections)
        }
    }

    @Test fun changingSearchRetiresPostedTapsBeforeReturningToTheSameList() = withEmojiKeyboard { keyboard ->
        val panel = openCustomSearch(keyboard)
        var selections = 0
        onMain {
            keyboard.onEmojiSelected = { selections++ }
            tap(checkNotNull(firstCell(panel)))
            panel.renderQuery("missing")
            panel.renderQuery("")
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertEquals(0, selections)
            tap(checkNotNull(firstCell(panel)))
        }
        instrumentation.waitForIdleSync()
        onMain { assertEquals(1, selections) }
    }

    @Test fun expandingSearchCandidatesCancelsAPostedExpressionTap() = withEmojiKeyboard { keyboard ->
        val panel = openCustomSearch(keyboard)
        var selections = 0
        onMain {
            keyboard.onEmojiSelected = { selections++ }
            keyboard.renderSearchDraft("ni", InputSessionState(snapshot = EngineSnapshot("ni", "ni",
                listOf(Candidate("fixture", "你")))))
        }
        await { firstCell(panel)?.isEnabled == true }
        onMain {
            tap(checkNotNull(firstCell(panel)))
            click(keyboard, UiR.string.expand_candidates)
            assertFalse(panel.isShown)
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertEquals(0, selections)
            click(keyboard, UiR.string.collapse_candidates)
            assertTrue(panel.isShown)
            tap(checkNotNull(firstCell(panel)))
        }
        instrumentation.waitForIdleSync()
        onMain { assertEquals(1, selections) }
    }

    @Test fun closingSearchRetiresAPostedTapEvenWithTheSameRows() = withEmojiKeyboard { keyboard ->
        val panel = openCustomSearch(keyboard)
        var selections = 0
        onMain {
            keyboard.onEmojiSelected = { selections++ }
            tap(checkNotNull(firstCell(panel)))
            click(panel, UiR.string.expression_close_search)
            assertFalse(keyboard.isSearchEditing)
        }
        instrumentation.waitForIdleSync()
        onMain { assertEquals(0, selections) }
    }

    @Test fun identicalRecentAndCustomRowsDoNotShareAPendingTap() = withEmojiKeyboard { keyboard ->
        val panel = openCustomSearch(keyboard)
        var selections = 0
        onMain {
            keyboard.onEmojiSelected = { selections++ }
            tap(checkNotNull(firstCell(panel)))
            click(panel, UiR.string.expression_recent)
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertEquals(0, selections)
            tap(checkNotNull(firstCell(panel)))
        }
        instrumentation.waitForIdleSync()
        onMain { assertEquals(1, selections) }
    }

    private fun openCustomSearch(
        keyboard: ZeroInputView,
        library: PersonalExpressionsUi = PersonalExpressionsUi(custom = listOf(
            EmojiEntry("(fixture)", EmojiCategory.CUSTOM, "fixture ni", customId = "public"),
        )),
    ): EmojiPanelView {
        lateinit var panel: EmojiPanelView
        onMain {
            keyboard.renderExpressions(true, library, listOf(library.custom.single().value))
            panel = visible(keyboard).filterIsInstance<EmojiPanelView>().single()
            click(panel, UiR.string.expression_custom)
            click(panel, UiR.string.expression_search)
        }
        await { (firstCell(panel) as? TextView)?.text?.toString() == "(fixture)" }
        return panel
    }

    private fun firstCell(panel: EmojiPanelView): View? =
        visible(panel).filterIsInstance<RecyclerView>().single().findViewHolderForAdapterPosition(0)?.itemView

    private fun withEmojiKeyboard(action: (ZeroInputView) -> Unit) {
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
        val keyboard = activity.keyboard
        try {
            onMain { click(keyboard, UiR.string.expression_smileys) }
            instrumentation.waitForIdleSync()
            action(keyboard)
        } finally { onMain { keyboard.release(); activity.finish() } }
    }

    private fun tapFirstEmoji(keyboard: ZeroInputView) {
        val panel = visible(keyboard).filterIsInstance<EmojiPanelView>().single()
        val grid = visible(panel).filterIsInstance<RecyclerView>().single()
        tap(checkNotNull(grid.findViewHolderForAdapterPosition(0)).itemView)
    }

    private fun tap(view: View) {
        val time = SystemClock.uptimeMillis()
        touch(view, time, MotionEvent.ACTION_DOWN)
        touch(view, time, MotionEvent.ACTION_UP)
    }

    private fun touch(view: View, time: Long, action: Int) {
        val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, 16f, 16f, 0)
        try { assertTrue(view.dispatchTouchEvent(event)) } finally { event.recycle() }
    }

    @Test fun searchAndSubtagsKeepTheKeyboardInsideTheMeasuredWindow() {
        for (width in listOf(320, 411, 800)) {
            val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, KeyboardPreviewFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
            lateinit var panel: ZeroInputView
            lateinit var expressions: EmojiPanelView
            try {
                onMain {
                    panel = ZeroInputView(context(false, width))
                    activity.keyboard.release()
                    activity.setContentView(panel)
                    panel.renderExpressions(true, PersonalExpressionsUi(), emptyList())
                    measure(panel, width, null)
                    click(panel, UiR.string.expression_smileys)
                    click(panel, UiR.string.expression_kaomoji)
                    click(panel, UiR.string.expression_search)
                    measure(panel, width, null)
                    expressions = visible(panel).filterIsInstance<EmojiPanelView>().single()
                    expressions.appendQuery("kaixin")
                }
                await { firstCell(expressions)?.isEnabled == true }
                onMain {
                    measure(panel, width, null)
                    assertTrue(expressions.height >= dp(panel, 224))
                    assertTrue(panel.height < dp(panel, if (width == 800) 411 else 700))
                    assertTrue(visible(expressions).filterIsInstance<TextView>().any { it.text.toString() == "^_^" })
                    verifyCells(expressions)
                    save(panel, "expression-search-$width.png")
                }
            } finally { onMain { panel.release(); activity.finish() } }
        }
    }

    @Test fun rapidSearchReplacesOneSnapshotWithoutPublishingAnIntermediateEmptyList() {
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
        lateinit var panel: EmojiPanelView
        val notifications = mutableListOf<Int>()
        try {
            onMain {
                panel = EmojiPanelView(context(false, 320))
                activity.keyboard.release()
                activity.setContentView(panel)
                panel.renderPersonal(true, PersonalExpressionsUi(), emptyList())
                click(panel, UiR.string.expression_kaomoji)
                click(panel, UiR.string.expression_search)
            }
            instrumentation.waitForIdleSync()
            onMain {
                val adapter = checkNotNull(visible(panel).filterIsInstance<RecyclerView>().single().adapter)
                assertTrue(adapter.itemCount > 0)
                adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                    override fun onChanged() { notifications += adapter.itemCount }
                    override fun onItemRangeChanged(positionStart: Int, itemCount: Int) { notifications += adapter.itemCount }
                    override fun onItemRangeInserted(positionStart: Int, itemCount: Int) { notifications += adapter.itemCount }
                    override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) { notifications += adapter.itemCount }
                })
                listOf("k", "ka", "kai", "kaix", "kaixin").forEach(panel::renderQuery)
                assertTrue("Existing rows remain until the replacement is ready", adapter.itemCount > 0)
                assertTrue(notifications.isEmpty())
            }
            await { notifications.isNotEmpty() && firstCell(panel)?.isEnabled == true }
            onMain {
                assertTrue(notifications.isNotEmpty())
                assertTrue("No observer may see an intermediate empty snapshot", notifications.all { it > 0 })
            }
        } finally { onMain { activity.finish() } }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            onMain { ready = condition() }
            if (ready) return
            SystemClock.sleep(20)
        }
        fail("Expression background search did not complete")
    }

    private fun context(night: Boolean, width: Int): android.content.Context {
        val target = instrumentation.targetContext
        val config = Configuration(target.resources.configuration).apply {
            screenWidthDp = width
            screenHeightDp = if (width == 800) 411 else 914
            orientation = if (width == 800) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
            uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or
                if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            setLocale(java.util.Locale.SIMPLIFIED_CHINESE)
        }
        return ContextThemeWrapper(target.createConfigurationContext(config), R.style.Theme_ZeroInput_InputMethod)
    }

    private fun measure(view: View, width: Int, height: Int?) {
        view.measure(View.MeasureSpec.makeMeasureSpec(dp(view, width), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(view, height ?: view.resources.configuration.screenHeightDp),
                if (height == null) View.MeasureSpec.AT_MOST else View.MeasureSpec.EXACTLY))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun verifyCells(panel: View) {
        val grid = visible(panel).filterIsInstance<RecyclerView>().single()
        for (i in 0 until grid.childCount) {
            val cell = grid.getChildAt(i) as TextView
            assertTrue(cell.left >= 0 && cell.right <= grid.width)
            val layout = checkNotNull(cell.layout)
            assertEquals(cell.text.length, layout.getLineEnd(layout.lineCount - 1))
            assertTrue(cell.height >= layout.height + cell.compoundPaddingTop + cell.compoundPaddingBottom)
            for (line in 0 until layout.lineCount) assertEquals(0, layout.getEllipsisCount(line))
        }
    }

    private fun save(view: View, name: String) {
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "expression-fixtures").apply { mkdirs() }
        File(directory, name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    private fun click(root: View, label: Int) {
        visible(root).first { it.contentDescription?.toString() == root.context.getString(label) }.performClick()
    }
    private fun visible(view: View): List<View> = if (view.visibility != View.VISIBLE) emptyList() else listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { visible(view.getChildAt(it)) } else emptyList()
    private fun dp(view: View, value: Int) = (value * view.resources.displayMetrics.density).toInt()
    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }
}
