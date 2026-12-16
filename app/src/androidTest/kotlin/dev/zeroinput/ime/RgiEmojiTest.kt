package dev.zeroinput.ime

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.input.LocalDraftInput
import dev.zeroinput.ime.input.UnicodeDeletionBoundary
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.ui.DraftCaretUi
import dev.zeroinput.ime.ui.EmojiCatalog
import dev.zeroinput.ime.ui.EmojiEntry
import dev.zeroinput.ime.ui.EmojiPanelView
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.PersonalExpressionsUi
import java.io.Closeable
import java.nio.CharBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

/** Public fixtures only. This test deliberately runs on API 26 as well as newer Android. */
@RunWith(AndroidJUnit4::class)
class RgiEmojiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before fun preparePublicCatalogOnItsWorker() {
        val latch = CountDownLatch(1)
        var ready = false
        var mainCallback = false
        lateinit var handle: Closeable
        onMain {
            handle = EmojiCatalog.prepare(instrumentation.targetContext) {
                ready = it
                mainCallback = Looper.myLooper() == Looper.getMainLooper()
                latch.countDown()
            }
        }
        try {
            assertTrue("Emoji background preparation timed out", latch.await(15, TimeUnit.SECONDS))
            assertTrue(ready)
            assertTrue(mainCallback)
        } finally { handle.close() }
    }

    @Test fun deletionKeepsOptionalPresentationSequencesWhole() {
        for (value in listOf("👩‍❤‍💋‍👩", "👩‍❤️‍💋‍👩", "🏳‍🌈", "1\u20E3")) {
            assertEquals(value.length, EmojiCatalog.longestEmojiSuffixLength("public-prefix" + value))
            assertEquals(value.length, UnicodeDeletionBoundary.precedingLength("public-prefix" + value))
        }
        assertEquals(1, UnicodeDeletionBoundary.precedingLength("123"))
    }

    @Test fun deletionKeepsBundledEmojiWholeEvenWithATrailingCombiningMark() {
        for (entry in EmojiCatalog.entries) {
            if (entry.artworkKey == null || entry.isComponent) continue
            for (cluster in listOf(entry.value, entry.value + "\u0301")) {
                assertEquals("Boundary for public emoji ${entry.artworkKey}", cluster.length,
                    UnicodeDeletionBoundary.precedingLength("a$cluster"))
                val text = "a${cluster}z"
                for (offset in 1 until cluster.length) {
                    assertEquals("Caret for public emoji ${entry.artworkKey} at $offset", 1,
                        UnicodeDeletionBoundary.caretAtOrBefore(text, 1 + offset))
                    assertEquals("Edit for public emoji ${entry.artworkKey} at $offset", 1 + cluster.length,
                        UnicodeDeletionBoundary.caretAfterEdit(text, 1 + offset))
                }
                assertEquals(1 + cluster.length, UnicodeDeletionBoundary.caretAtOrBefore(text, 1 + cluster.length))
                assertEquals(1, UnicodeDeletionBoundary.caretAfterEdit(text, 1))
                assertEquals(1 + cluster.length, UnicodeDeletionBoundary.caretAfterEdit(text, 1 + cluster.length))
            }
        }
    }

    @Test fun mutableDraftBoundariesUseOnlyTheRequestedRangeWithoutStringCopies() {
        val text = StringBuilder("a".repeat(4096))
        var end = text.length
        val draft = object : CharSequence {
            override val length get() = text.length
            override fun get(index: Int): Char {
                check(index < end) { "Unexpected suffix read" }
                return text[index]
            }
            override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
                error("Unexpected draft slice")
            override fun toString(): String = error("Unexpected draft copy")
        }
        for (cluster in listOf("🫱🏻‍🫲🏿", "👨‍👩‍👧‍👦", "🐦‍🔥", "🇨🇳", "e" + "\u0301".repeat(80))) {
            text.setLength(4096)
            text.append(cluster)
            end = text.length
            assertEquals(4096, UnicodeDeletionBoundary.caretAtOrBefore(draft, end - 1))
            text.append("tail")
            assertEquals(cluster.length, UnicodeDeletionBoundary.precedingLength(CharBuffer.wrap(draft, 0, end)))
        }
    }

    @Test fun draftCaretAndBackspaceTreatJoinedEmojiAsOneCharacter() = onMain {
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        var cursor = DraftCaretUi(0, 0)
        LocalDraftInput({ graph }, { false }, {}, { _, _, _ -> }, maxChars = 64,
            renderCaret = { cursor = it }).use { draft ->
            draft.start(InputLanguage.ENGLISH)
            for (cluster in listOf("🫱🏻‍🫲🏿", "👨‍👩‍👧‍👦", "🐦‍🔥", "👩🏽‍🚀\u0301", "1️⃣")) {
                assertTrue(draft.replaceCommittedText("a${cluster}z"))
                for (offset in 1 until cluster.length) {
                    draft.handle(KeyboardAction.MoveDraftCaret(1 + offset, cursor.revision))
                    assertEquals("Inside cluster at $offset", 1, cursor.offset)
                }
                draft.handle(KeyboardAction.LiteralText("x"))
                assertEquals("ax${cluster}z", draft.committedText())
                draft.handle(KeyboardAction.MoveDraftCaret(2 + cluster.length, cursor.revision))
                draft.handle(KeyboardAction.Backspace)
                assertEquals("axz", draft.committedText())
            }
        }
    }

    @Test fun joiningTwoEmojiMovesPastTheWholeSequenceAndItsMarks() = onMain {
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        var cursor = DraftCaretUi(0, 0)
        LocalDraftInput({ graph }, { false }, {}, { _, _, _ -> }, maxChars = 64,
            renderCaret = { cursor = it }).use { draft ->
            draft.start(InputLanguage.ENGLISH)
            for ((left, right) in listOf("🐦" to "🔥", "🫱🏻" to "🫲🏿", "👩" to "❤️‍💋‍👩")) {
                assertTrue(draft.replaceCommittedText("a$left$right\u0301!"))
                draft.handle(KeyboardAction.MoveDraftCaret(1 + left.length, cursor.revision))
                draft.handle(KeyboardAction.LiteralText("\u200D"))
                assertEquals("a$left\u200D$right\u0301!", draft.committedText())
                assertEquals(draft.length - 1, cursor.offset)
                draft.handle(KeyboardAction.Backspace)
                assertEquals("a!", draft.committedText())
            }
        }
    }

    @Test fun flagDeletionRespectsRegionalIndicatorPairingFromTheStartOfEachRun() {
        val c = "🇨"
        val n = "🇳"
        for (prefix in listOf("", "public-prefix", "👩‍👩‍👧‍👦")) {
            for (count in 1..12) {
                val run = (0 until count).joinToString("") { if (it % 2 == 0) c else n }
                assertEquals(if (count % 2 == 0) 4 else 2,
                    UnicodeDeletionBoundary.precedingLength(prefix + run))
            }
        }
        assertEquals(2, UnicodeDeletionBoundary.precedingLength("🇨🇳 🇨"))
        val clipped = "🇳🇨\u0301"
        assertEquals(3, UnicodeDeletionBoundary.editorDeletion(clipped, clipped.length + 2)?.length)
        assertEquals(3, UnicodeDeletionBoundary.editorDeletion(clipped, null)?.length)
        assertEquals(clipped.length, UnicodeDeletionBoundary.editorDeletion(clipped, clipped.length)?.length)
    }

    @Test fun replacementSpansCannotSplitAnyBundledEmojiBeforeALabel() {
        val drawable = android.graphics.drawable.ColorDrawable(Color.BLUE)
        for (entry in EmojiCatalog.entries) {
            if (entry.artworkKey == null || entry.isComponent) continue
            val value = entry.value
            var offset = Character.charCount(value.codePointAt(0))
            while (offset < value.length) {
                val text = android.text.SpannableString("前$value[笑]")
                text.setSpan(android.text.style.ImageSpan(drawable), 1 + offset, text.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                assertNull("Unsafe boundary in public emoji ${entry.artworkKey} at $offset",
                    UnicodeDeletionBoundary.editorDeletion(text, text.length))
                offset += Character.charCount(value.codePointAt(offset))
            }
        }
    }

    @Test fun preparedPublicCatalogHasEveryRgiSequenceAndComponent() {
        assertTrue(EmojiCatalog.isReady)
        assertEquals("18.0", EmojiCatalog.unicodeVersion)
        val entries = EmojiCatalog.entries.filter { it.artworkKey != null }
        assertEquals(3972, entries.size)
        assertEquals(3963, entries.count { !it.isComponent })
        assertEquals(9, entries.count { it.isComponent })
        assertEquals(3972, entries.map { it.value }.distinct().size)
        assertEquals(15, EmojiCatalog.maximumEmojiUtf16Length)
    }

    @Test fun newestZwjToneCountryAndSubdivisionCellsRenderBundledArtAndSubmitExactText() = withPanel { panel ->
        val newest = String(Character.toChars(0x1FAEB))
        val values = listOf(newest, "👩🏽‍🚀", "🫱🏻‍🫲🏿", "🇨🇳", "🏴\uDB40\uDC67\uDB40\uDC62\uDB40\uDC73\uDB40\uDC63\uDB40\uDC74\uDB40\uDC7F")
        var selected: String? = null
        onMain { panel.onEmojiSelected = { selected = it.value }; click(panel, UiR.string.expression_search) }
        for (value in values) {
            val entry = requireNotNull(EmojiCatalog.find(value))
            val source = instrumentation.targetContext.assets.open("emoji/18.0/images/${entry.artworkKey}.webp")
                .use { requireNotNull(BitmapFactory.decodeStream(it)) }
            try {
                search(panel, value)
                // RecyclerView can detach a matching cell between two main-thread
                // turns. Observe readiness and exercise that same cell atomically.
                await {
                    val cell = cell(panel, entry) ?: return@await false
                    if (cell.text.isNotEmpty() || cell.width == 0 || cell.height == 0) return@await false
                    assertTrue(cell.width >= dp(cell, 48) && cell.height >= dp(cell, 48))
                    assertBundledPixels(cell, source)
                    selected = null
                    cell.performClick()
                    assertEquals(value, selected)
                    assertEquals(value.length, EmojiCatalog.longestEmojiSuffixLength(value))
                    true
                }
            } finally { source.recycle() }
        }
    }

    @Test fun restrictedPersonalizationStillOffersAccessibleOfflineSkinToneVariants() = withPanel { panel ->
        val base = requireNotNull(EmojiCatalog.find("👍"))
        val toned = requireNotNull(EmojiCatalog.find("👍🏻"))
        var selected: String? = null
        onMain {
            panel.renderPersonal(false, PersonalExpressionsUi(), emptyList())
            panel.onEmojiSelected = { selected = it.value }
            click(panel, UiR.string.expression_search)
        }
        search(panel, base.value)
        await { cell(panel, base)?.text?.isEmpty() == true }
        onMain { requireNotNull(cell(panel, base)).performLongClick() }
        val variants = panel.context.getString(UiR.string.expression_variants)
        awaitAccessible { clickableAccessible(variants) != null }
        assertNull(findAccessible(panel.context.getString(UiR.string.expression_favorite)))
        assertTrue("Accessible variants menu row rejected click",
            requireNotNull(clickableAccessible(variants)).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        val label = label(panel, toned)
        val close = panel.context.getString(UiR.string.expression_close_variants)
        awaitAccessible { findAccessible(close) != null && clickableAccessible(label) != null }
        assertTrue("Accessible tone variant rejected click",
            requireNotNull(clickableAccessible(label)).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        await { selected == toned.value }
        assertEquals(toned.value, selected)
    }

    @Test fun rebindDuringLongPressCannotOpenTheOldMenu() = withPanel { panel ->
        val base = requireNotNull(EmojiCatalog.find("👍"))
        onMain { click(panel, UiR.string.expression_search) }
        search(panel, base.value)
        await { cell(panel, base)?.text?.isEmpty() == true }
        var reviews = 0
        onMain {
            panel.onUserInteraction = { reviews++; rebindCell(panel, base) }
            assertTrue(requireNotNull(cell(panel, base)).performLongClick())
            assertEquals(1, reviews)
            panel.onUserInteraction = {}
        }
        instrumentation.waitForIdleSync()
        val variants = panel.context.getString(UiR.string.expression_variants)
        assertNull(findAccessible(variants))
        onMain { assertTrue(requireNotNull(cell(panel, base)).performLongClick()) }
        awaitAccessible { clickableAccessible(variants) != null }
    }

    @Test fun reusingTheAnchorClosesItsVariantsAndLeavesTheFreshCellUsable() = withPanel { panel ->
        val base = requireNotNull(EmojiCatalog.find("👍"))
        var commits = 0
        onMain { panel.onEmojiSelected = { commits++ }; click(panel, UiR.string.expression_search) }
        search(panel, base.value)
        await { cell(panel, base)?.text?.isEmpty() == true }
        onMain { assertTrue(requireNotNull(cell(panel, base)).performLongClick()) }
        val variants = panel.context.getString(UiR.string.expression_variants)
        awaitAccessible { clickableAccessible(variants) != null }
        assertTrue(requireNotNull(clickableAccessible(variants)).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        val close = panel.context.getString(UiR.string.expression_close_variants)
        awaitAccessible { findAccessible(close) != null }
        onMain { rebindCell(panel, base) }
        awaitAccessible { findAccessible(close) == null && findAccessible(label(panel, base)) != null }
        onMain {
            assertEquals(0, commits)
            assertTrue(requireNotNull(cell(panel, base)).performClick())
            assertEquals(1, commits)
        }
    }

    @Test fun favoriteNeedsTheOriginalCellThroughTheLastPrivacyReview() = withPanel { panel ->
        val base = requireNotNull(EmojiCatalog.find("👍"))
        var favorites = 0
        var reviews = 0
        onMain {
            panel.renderPersonal(true, PersonalExpressionsUi(), emptyList())
            panel.onFavoriteRequested = { _, _ -> favorites++ }
            click(panel, UiR.string.expression_search)
        }
        search(panel, base.value)
        await { cell(panel, base)?.text?.isEmpty() == true }
        val favorite = panel.context.getString(UiR.string.expression_favorite)
        for (replace in listOf(true, false)) {
            onMain {
                panel.onUserInteraction = {}
                assertTrue(requireNotNull(cell(panel, base)).performAccessibilityAction(
                    AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
                panel.onUserInteraction = {
                    reviews++
                    if (replace) rebindCell(panel, base)
                }
            }
            awaitAccessible { clickableAccessible(favorite) != null }
            assertTrue(requireNotNull(clickableAccessible(favorite)).performAction(AccessibilityNodeInfo.ACTION_CLICK))
            awaitAccessible { findAccessible(favorite) == null && findAccessible(label(panel, base)) != null }
            onMain {
                assertEquals(if (replace) 1 else 2, reviews)
                assertEquals(if (replace) 0 else 1, favorites)
            }
        }
    }

    private fun rebindCell(panel: EmojiPanelView, entry: EmojiEntry) {
        val grid = descendants(panel).filterIsInstance<RecyclerView>().single()
        val holder = grid.getChildViewHolder(requireNotNull(cell(panel, entry)))
        @Suppress("UNCHECKED_CAST")
        val adapter = grid.adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>
        adapter.onBindViewHolder(holder, holder.bindingAdapterPosition)
    }

    @Test fun sessionResetDuringLongPressCannotReopenTheVariantsMenu() = withPanel { panel ->
        val entry = requireNotNull(EmojiCatalog.find("👍"))
        var interactions = 0
        onMain { click(panel, UiR.string.expression_search) }
        search(panel, entry.value)
        await { cell(panel, entry)?.text?.isEmpty() == true }
        onMain {
            panel.onUserInteraction = { interactions++; panel.clearSession() }
            assertTrue(requireNotNull(cell(panel, entry)).performLongClick())
            assertEquals(1, interactions)
            assertFalse(panel.isSearchActive)
        }
        instrumentation.waitForIdleSync()
        val search = panel.context.getString(UiR.string.expression_search)
        awaitAccessible { findAccessible(search) != null }
        assertNull(findAccessible(panel.context.getString(UiR.string.expression_variants)))
    }

    @Test fun sessionResetDismissesVariantMenuAndRejectsAnOldCellClick() = withPanel { panel ->
        val entry = requireNotNull(EmojiCatalog.find("👍"))
        var commits = 0
        onMain { panel.onEmojiSelected = { commits++ }; click(panel, UiR.string.expression_search) }
        search(panel, entry.value)
        await { cell(panel, entry)?.text?.isEmpty() == true }
        lateinit var old: TextView
        onMain { old = requireNotNull(cell(panel, entry)); old.performLongClick() }
        val variants = panel.context.getString(UiR.string.expression_variants)
        awaitAccessible { findAccessible(variants) != null }
        onMain { panel.clearSession(); old.performClick(); assertEquals(0, commits) }
        awaitAccessible { findAccessible(variants) == null }
    }

    private fun assertBundledPixels(cell: TextView, source: Bitmap) {
        val actual = Bitmap.createBitmap(cell.width, cell.height, Bitmap.Config.ARGB_8888)
        val expected = Bitmap.createBitmap(cell.width, cell.height, Bitmap.Config.ARGB_8888)
        try {
            cell.draw(Canvas(actual))
            val size = minOf(32 * cell.resources.displayMetrics.density, (cell.width - cell.paddingLeft - cell.paddingRight).toFloat(),
                (cell.height - cell.paddingTop - cell.paddingBottom).toFloat())
            val left = (cell.width - size) / 2
            val top = (cell.height - size) / 2
            Canvas(expected).drawBitmap(source, null, RectF(left, top, left + size, top + size),
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            var compared = 0
            for (y in top.toInt() until (top + size).toInt()) for (x in left.toInt() until (left + size).toInt()) {
                val pixel = expected.getPixel(x, y)
                if (Color.alpha(pixel) == 255) {
                    assertEquals("Opaque bundled image pixels must match the rendered cell", pixel, actual.getPixel(x, y))
                    compared++
                }
            }
            assertTrue(compared > 50)
        } finally { actual.recycle(); expected.recycle() }
    }

    private fun search(panel: EmojiPanelView, value: String) {
        onMain { panel.renderQuery(value) }
    }

    private fun cell(panel: EmojiPanelView, entry: EmojiEntry): TextView? =
        descendants(panel).filterIsInstance<RecyclerView>().single().let { grid ->
            (0 until grid.childCount).map { grid.getChildAt(it) }.filterIsInstance<TextView>()
                .firstOrNull { it.isEnabled && it.contentDescription?.toString() == label(panel, entry) }
        }

    private fun label(panel: EmojiPanelView, entry: EmojiEntry): String =
        if (panel.resources.configuration.locales[0].language == "zh") entry.name else entry.englishName

    private fun withPanel(action: (EmojiPanelView) -> Unit) {
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
        lateinit var panel: EmojiPanelView
        try {
            onMain {
                panel = EmojiPanelView(activity.keyboard.context)
                activity.keyboard.release()
                activity.setContentView(FrameLayout(panel.context).apply {
                    addView(panel, FrameLayout.LayoutParams(-1, dp(panel, 288), Gravity.BOTTOM))
                })
            }
            instrumentation.waitForIdleSync()
            // A rotation from the launcher can leave accessibility on the previous
            // window even after the activity's main queue has drained.
            await { panel.hasWindowFocus() }
            val search = panel.context.getString(UiR.string.expression_search)
            awaitAccessible { clickableAccessible(search) != null }
            action(panel)
        } finally { onMain { panel.clearSession(); activity.finish() } }
    }

    private fun click(view: View, label: Int) {
        descendants(view).first { it.contentDescription?.toString() == view.context.getString(label) }.performClick()
    }

    private fun findAccessible(label: String): AccessibilityNodeInfo? {
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.text?.toString() == label || node.contentDescription?.toString() == label) return node
            for (index in 0 until node.childCount) node.getChild(index)?.let { find(it)?.let { found -> return found } }
            return null
        }
        val automation = instrumentation.uiAutomation
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) automation.clearCache()
        return automation.rootInActiveWindow?.let(::find)
    }

    private fun clickableAccessible(label: String): AccessibilityNodeInfo? {
        var node = findAccessible(label)
        // AppCompat menu labels are children of the actionable ListMenuItemView row.
        // TalkBack delegates activation to that ancestor rather than clicking the title TextView.
        repeat(8) {
            val current = node ?: return null
            if (current.isEnabled && current.isClickable &&
                current.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }) return current
            node = current.parent
        }
        return null
    }

    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            onMain { ready = condition() }
            if (ready) return
            SystemClock.sleep(20)
        }
        fail("Emoji UI did not reach the required state")
    }

    private fun awaitAccessible(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(20)
        }
        fail("Emoji accessibility state did not become available")
    }

    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun dp(view: View, value: Int): Int = (value * view.resources.displayMetrics.density).toInt()
    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        requireNotNull(result).getOrThrow()
    }
}
