package dev.zeroinput.ime

import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport
import dev.zeroinput.ime.testing.DeviceTouch
import dev.zeroinput.ime.testing.InputFixtureActivity
import dev.zeroinput.ime.ui.EmojiCatalog
import dev.zeroinput.ime.ui.EmojiPanelView
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.KeyboardPanel
import dev.zeroinput.ime.ui.KeyboardPlacement
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.languagepack.PublicResourceCatalog
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class InternalSearchInputTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun heldKeysDoNotResumeWhenReturningFromShapeResults() = withEditor { activity ->
        onMain {
            labelled(UiR.string.shape_open).performClick()
            "qingaa".forEach { letter -> letterKey(letter).performClick() }
        }
        val held = physicalKey(KeyEvent.KEYCODE_DEL)
        val ime = onMain {
            inputService().also {
                assertTrue(it.onKeyDown(held.keyCode, held))
                assertTrue(it.onKeyDown(held.keyCode, KeyEvent.changeTimeRepeat(held, SystemClock.uptimeMillis(), 1)))
            }
        }
        awaitShapeChoice("qing", "青")
        onMain { assertTrue(checkNotNull(shapeChoice("青")).performClick()) }
        awaitShapeChoice("青", "清")
        val paused = physicalKey(KeyEvent.KEYCODE_A)
        onMain {
            assertTrue(ime.onKeyDown(paused.keyCode, paused))
            labelled(UiR.string.shape_reset).performClick()
        }
        await { hasShapeStatus("qing") }
        onMain {
            for (press in listOf(held, paused)) {
                assertTrue(ime.onKeyDown(press.keyCode, KeyEvent.changeTimeRepeat(press, SystemClock.uptimeMillis(), 2)))
                assertTrue(ime.onKeyUp(press.keyCode, KeyEvent.changeAction(press, KeyEvent.ACTION_UP)))
                assertTrue(hasShapeStatus("qing"))
            }
            val fresh = physicalKey(KeyEvent.KEYCODE_DEL)
            assertTrue(ime.onKeyDown(fresh.keyCode, fresh))
            assertTrue(ime.onKeyUp(fresh.keyCode, KeyEvent.changeAction(fresh, KeyEvent.ACTION_UP)))
        }
        await { hasShapeStatus("qin") }
        onMain { assertTrue(activity.editor.text.isEmpty()) }
    }

    @Test fun clearingShapeQueryCancelsPressedLettersUntilANewTap() = withEditor { activity ->
        onMain { labelled(UiR.string.shape_open).performClick() }
        await { letterKey('q').width > 0 }
        onMain {
            "qing".forEach { letterKey(it).performClick() }
            val key = letterKey('a')
            holdAcross(key) { labelled(UiR.string.shape_reset).performClick() }
            assertTrue(hasShapeStatus(key.context.getString(UiR.string.shape_choose_radical)))
            "qing".forEach { letterKey(it).performClick() }
        }
        awaitShapeChoice("qing", "青")
        onMain { assertTrue(activity.editor.text.isEmpty()) }
    }

    @Test fun backFromShapeDefinitionKeepsTheQueryAndResultList() = withEditor { activity ->
        openShapeQuery()
        onMain {
            val seed = checkNotNull(shapeChoice("青"))
            assertTrue(seed.performLongClick())
            assertFalse(seed.isShown)
            assertTrue(checkNotNull(panel()).navigateBack())
            assertTrue("Back should reveal the same query", seed.isShown && hasShapeStatus("qing"))
            seed.performClick()
        }
        awaitShapeChoice("青", "清")
        onMain {
            val result = checkNotNull(shapeChoice("清"))
            assertTrue(result.performLongClick())
            assertFalse(result.isShown)
            labelled(UiR.string.keyboard_return).performClick()
            assertTrue("Back should reveal the same results", result.isShown && hasShapeStatus("青"))
            assertTrue(activity.editor.text.isEmpty())
            result.performClick()
        }
        await { activity.editor.text.toString() == "清" && panel()?.isShapeLookupOpen == false }
    }

    @Test fun hiddenShapeResultsCannotCommitOrReplaceTheDefinition() = withEditor { activity ->
        openShapeQuery()
        onMain { checkNotNull(shapeChoice("青")).performClick() }
        awaitShapeChoice("青", "清")
        onMain {
            val result = checkNotNull(shapeChoice("清"))
            val other = (result.parent as RecyclerView).let { list ->
                (0 until list.childCount).map { list.getChildAt(it) }.first { it !== result }
            }
            assertTrue(result.performLongClick())
            assertFalse(result.isShown)
            other.performLongClick()
            assertTrue(views(checkNotNull(panel())).filterIsInstance<TextView>().any {
                it.isShown && it.text.startsWith("清\n")
            })
            result.performClick()
            assertTrue(checkNotNull(panel()).isShapeLookupOpen)
            labelled(UiR.string.shape_reset).performClick()
            assertTrue(result.isShown)
            assertTrue(activity.editor.text.isEmpty())
        }
    }

    @Test fun cancelledShapePressCannotCommitOnRelease() = withEditor { activity ->
        openShapeQuery()
        onMain { checkNotNull(shapeChoice("青")).performClick() }
        awaitShapeChoice("青", "清")
        onMain {
            val result = checkNotNull(shapeChoice("清"))
            holdAcross(result) { checkNotNull(panel()).cancelPendingGestures() }
            assertTrue("Release after cancellation must not select", result.isShown)
            assertTrue(activity.editor.text.isEmpty())
            result.performClick()
        }
        await { activity.editor.text.toString() == "清" }
    }

    @Test fun acceptedShapeCannotCloseTheNextEditorsQuery() = checkShapeWrite(ShapeInterruption.RESTART)

    @Test fun acceptedShapeCannotCloseTheRestoredSeedList() = checkShapeWrite(ShapeInterruption.RESET)

    @Test fun acceptedShapeCannotDismissANewerDefinition() = checkShapeWrite(ShapeInterruption.DEFINITION)

    @Test fun nestedShapeSelectionCannotRepeatTheWrite() = checkShapeWrite(ShapeInterruption.REENTER)

    @Test fun rejectedShapeCanBeSelectedAgainAfterTheWriteReturns() = checkShapeWrite(ShapeInterruption.REJECT)

    private enum class ShapeInterruption { RESTART, RESET, DEFINITION, REENTER, REJECT }

    @Suppress("DEPRECATION") // Simulate a synchronous callback from the editor handling commitText.
    private fun checkShapeWrite(interruption: ShapeInterruption) = withEditor { activity ->
        val service = onMain { inputService() }
        val ime = onMain { service.onCreateInputMethodInterface() }
        val original = onMain { checkNotNull(service.currentInputConnection) }
        val info = onMain { checkNotNull(service.currentInputEditorInfo) }
        var attempts = 0
        val editor = object : InputConnectionWrapper(original, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                assertTrue(text.toString() == "清")
                if (++attempts == 1) {
                    when (interruption) {
                        ShapeInterruption.RESTART -> {
                            ime.restartInput(original, info)
                            labelled(UiR.string.shape_open).performClick()
                            checkNotNull(panel()).onShapeAction(KeyboardAction.Text("q"))
                            assertTrue(panel()?.isShapeLookupOpen == true)
                        }
                        ShapeInterruption.RESET -> labelled(UiR.string.shape_reset).performClick()
                        ShapeInterruption.DEFINITION -> assertTrue(checkNotNull(shapeChoice("清")).performLongClick())
                        ShapeInterruption.REENTER -> checkNotNull(shapeChoice("清")).performClick()
                        ShapeInterruption.REJECT -> return false
                    }
                }
                return true
            }
        }
        try {
            onMain { ime.restartInput(editor, info) }
            openShapeQuery()
            onMain { checkNotNull(shapeChoice("青")).performClick() }
            awaitShapeChoice("青", "清")
            onMain {
                val result = checkNotNull(shapeChoice("清"))
                result.performClick()
                assertEquals(1, attempts)
                val owner = checkNotNull(panel())
                when (interruption) {
                    ShapeInterruption.REENTER -> assertFalse(owner.isShapeLookupOpen)
                    ShapeInterruption.REJECT -> {
                        assertTrue(result.isShown)
                        result.performClick()
                        assertEquals(2, attempts)
                        assertFalse(owner.isShapeLookupOpen)
                    }
                    ShapeInterruption.DEFINITION -> {
                        assertTrue(owner.isShapeLookupOpen && !result.isShown)
                        assertTrue(owner.navigateBack() && result.isShown)
                    }
                    else -> assertTrue("Old write closed a newer query", owner.isShapeLookupOpen)
                }
                assertTrue(activity.editor.text.isEmpty())
            }
            if (interruption == ShapeInterruption.RESTART) await { hasShapeStatus("q") }
            if (interruption == ShapeInterruption.RESET) awaitShapeChoice("qing", "青")
        } finally {
            onMain { ime.restartInput(original, info) }
        }
    }

    @Test fun heldResetCannotClearANewerShapeQuery() = withEditor { activity ->
        openShapeQuery()
        val reset = onMain { labelled(UiR.string.shape_reset) }
        val down = SystemClock.uptimeMillis()
        onMain { touch(reset, down, MotionEvent.ACTION_DOWN) }
        await { reset.isPressed }
        onMain {
            checkNotNull(panel()).dispatchKeyboardAction(KeyboardAction.Backspace)
            touch(reset, down, MotionEvent.ACTION_UP)
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertTrue("Stale reset cleared the query", views(checkNotNull(panel())).any {
                it.isShown && it.contentDescription == it.context.getString(UiR.string.shape_reset)
            })
        }
        await { hasShapeStatus("qin") }
        onMain {
            labelled(UiR.string.shape_reset).performClick()
            assertTrue(hasShapeStatus(activity.getString(UiR.string.shape_choose_radical)))
            assertTrue(activity.editor.text.isEmpty())
        }
    }

    private fun openShapeQuery() {
        onMain { labelled(UiR.string.shape_open).performClick() }
        await { letterKey('q').width > 0 }
        onMain { "qing".forEach { letterKey(it).performClick() } }
        awaitShapeChoice("qing", "青")
    }

    private fun holdAcross(view: View, change: () -> Unit) {
        val down = SystemClock.uptimeMillis()
        touch(view, down, MotionEvent.ACTION_DOWN)
        assertTrue(view.isPressed)
        change()
        touch(view, down, MotionEvent.ACTION_UP)
    }

    private fun touch(view: View, down: Long, action: Int) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, view.width / 2f, view.height / 2f, 0)
        try { assertTrue(view.dispatchTouchEvent(event)) } finally { event.recycle() }
    }

    private fun physicalKey(code: Int) = SystemClock.uptimeMillis().let { KeyEvent(it, it, KeyEvent.ACTION_DOWN, code, 0) }
    private fun letterKey(letter: Char) = keys().filterIsInstance<TextView>().first { it.text.toString() == letter.toString() }
    private fun hasShapeStatus(text: String) = views(checkNotNull(panel())).filterIsInstance<TextView>()
        .any { it.isShown && it.text.toString() == text }
    private fun shapeChoice(value: String) = views(checkNotNull(panel())).firstOrNull {
        it.isShown && it.contentDescription?.toString()?.substringBefore(' ') == value
    }

    private fun awaitShapeChoice(status: String, value: String) {
        await({ "Shape query did not settle" }) { hasShapeStatus(status) }
        await({ "Shape choice was not reachable by scrolling" }) {
            if (shapeChoice(value) != null) return@await true
            val list = views(checkNotNull(panel())).filterIsInstance<RecyclerView>().firstOrNull {
                it.isShown && it.height > 0 && !it.isLayoutRequested && it.canScrollVertically(1)
            }
            if (list != null) list.scrollBy(0, (list.height / 2).coerceAtLeast(1))
            false
        }
    }

    @Test fun heldBackspaceCannotFollowSearchBackIntoTheHostEditor() = withEditor { activity ->
        shell("input keyevent KEYCODE_1 KEYCODE_2")
        await { activity.editor.text.toString() == "12" }
        openExpressions()
        DeviceTouch.tapVisible { labelled(UiR.string.expression_search_input) }
        await { panel()?.isSearchEditing == true }
        shell("input keyevent KEYCODE_N KEYCODE_I KEYCODE_ENTER")
        val search = UiR.string.expression_search_input
        await { (labelled(search) as TextView).text.toString() == "ni" }
        val start = SystemClock.uptimeMillis()
        val key = KeyEvent.KEYCODE_DEL
        val held = KeyEvent(start, start, KeyEvent.ACTION_DOWN, key, 0)
        val service = onMain { inputService().also { assertTrue(it.onKeyDown(key, held)) } }
        await { (labelled(search) as TextView).text.toString() == "n" }
        onMain {
            assertTrue(service.onKeyDown(key, KeyEvent.changeTimeRepeat(held, SystemClock.uptimeMillis(), 1)))
            assertEquals(getSearchHint(), (labelled(search) as TextView).text.toString())
            assertTrue(checkNotNull(panel()).navigateBack())
        }
        await { panel()?.isSearchEditing == false }
        onMain {
            assertTrue(service.onKeyDown(key, KeyEvent.changeTimeRepeat(held, SystemClock.uptimeMillis(), 2)))
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertEquals("12", activity.editor.text.toString())
            assertTrue(service.onKeyUp(key, KeyEvent.changeAction(held, KeyEvent.ACTION_UP)))
        }
        shell("input keyevent KEYCODE_DEL")
        await { activity.editor.text.toString() == "1" }
    }

    @Suppress("DEPRECATION")
    @Test fun batchedRepeatCannotRestartBackspaceInTheHostAfterSearchCloses() = withEditor { activity ->
        shell("input keyevent KEYCODE_1 KEYCODE_2")
        await { activity.editor.text.toString() == "12" }
        openExpressions()
        DeviceTouch.tapVisible { labelled(UiR.string.expression_search_input) }
        await { panel()?.isSearchEditing == true }
        val held = physicalKey(KeyEvent.KEYCODE_DEL)
        val ime = onMain {
            inputService().also {
                assertTrue(held.dispatch(it, null, it))
                assertTrue(checkNotNull(panel()).navigateBack())
            }
        }
        await { panel()?.isSearchEditing == false }
        onMain {
            val batch = KeyEvent.changeAction(KeyEvent.changeTimeRepeat(held, SystemClock.uptimeMillis(), 3),
                KeyEvent.ACTION_MULTIPLE)
            assertTrue(batch.dispatch(ime, null, ime))
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertEquals("12", activity.editor.text.toString())
            assertTrue(KeyEvent.changeAction(held, KeyEvent.ACTION_UP).dispatch(ime, null, ime))
        }
        shell("input keyevent KEYCODE_DEL")
        await { activity.editor.text.toString() == "1" }
    }

    @Test fun editorRestartEndsAHeldKeyEvenWhenTheSameFieldKeepsFocus() = withEditor { activity ->
        val start = SystemClock.uptimeMillis()
        val key = KeyEvent.KEYCODE_1
        val held = KeyEvent(start, start, KeyEvent.ACTION_DOWN, key, 0)
        val service = onMain { inputService().also { assertTrue(it.onKeyDown(key, held)) } }
        await { activity.editor.text.toString() == "1" }
        val previous = onMain {
            val info = checkNotNull(service.currentInputEditorInfo)
            activity.getSystemService(InputMethodManager::class.java).restartInput(activity.editor)
            info
        }
        await { service.currentInputEditorInfo?.let { it !== previous } == true && panel() != null }
        onMain {
            assertTrue(service.onKeyDown(key, KeyEvent.changeTimeRepeat(held, SystemClock.uptimeMillis(), 1)))
            assertTrue(service.onKeyUp(key, KeyEvent.changeAction(held, KeyEvent.ACTION_UP)))
        }
        shell("input keyevent KEYCODE_2")
        await { activity.editor.text.toString() == "12" }
    }

    private fun inputService(): ZeroInputService {
        var context = checkNotNull(panel()).context
        while (context is ContextWrapper && context !is ZeroInputService) context = context.baseContext
        return context as ZeroInputService
    }

    private fun getSearchHint() = checkNotNull(panel()).context.getString(UiR.string.expression_search_hint)

    @Test fun keypadEnterCommitsTheSearchSpellingWithoutReachingTheHost() = withEditor { activity ->
        openExpressions()
        DeviceTouch.tapVisible { labelled(UiR.string.expression_search_input) }
        await { panel()?.isSearchEditing == true }
        var hostKeys = 0
        onMain {
            activity.editor.setOnKeyListener { _, code, _ ->
                if (code == KeyEvent.KEYCODE_NUMPAD_ENTER) hostKeys++
                false
            }
        }
        shell("input keyevent KEYCODE_N KEYCODE_I KEYCODE_NUMPAD_ENTER")
        instrumentation.waitForIdleSync()
        onMain {
            assertEquals(0, hostKeys)
            assertTrue(activity.editorActions.isEmpty())
            assertTrue(activity.editor.text.isEmpty())
            assertEquals("ni", (labelled(UiR.string.expression_search_input) as TextView).text.toString())
        }
    }

    @Suppress("DEPRECATION")
    @Test fun batchedCharactersStayOutOfTheHostOnlyWhileSearchOwnsInput() = withEditor { activity ->
        fun characters() = KeyEvent(SystemClock.uptimeMillis(), "abc", android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0)
        val ime = onMain { inputService().also { assertFalse(characters().dispatch(it, null, it)) } }
        openExpressions()
        DeviceTouch.tapVisible { labelled(UiR.string.expression_search_input) }
        await { panel()?.isSearchEditing == true }
        onMain {
            assertTrue(characters().dispatch(ime, null, ime))
            assertTrue(activity.editor.text.isEmpty())
            assertEquals(getSearchHint(), (labelled(UiR.string.expression_search_input) as TextView).text.toString())
            assertTrue(checkNotNull(panel()).navigateBack())
        }
        await { panel()?.isSearchEditing == false }
        onMain { assertFalse(characters().dispatch(ime, null, ime)) }
    }

    @Suppress("DEPRECATION")
    @Test fun batchedEditingKeysCannotSynthesizeFreshPressesInSearch() = withEditor { activity ->
        openExpressions()
        DeviceTouch.tapVisible { labelled(UiR.string.expression_search_input) }
        await { panel()?.isSearchEditing == true }
        shell("input keyevent KEYCODE_N KEYCODE_I KEYCODE_ENTER")
        fun query() = (labelled(UiR.string.expression_search_input) as TextView).text.toString()
        await { query() == "ni" }
        onMain {
            val ime = inputService()
            for (code in listOf(KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_A)) {
                val batch = KeyEvent.changeAction(KeyEvent.changeTimeRepeat(physicalKey(code), SystemClock.uptimeMillis(), 3),
                    KeyEvent.ACTION_MULTIPLE)
                assertTrue(batch.dispatch(ime, null, ime))
                assertEquals("ni", query())
            }
            assertTrue(activity.editor.text.isEmpty())
        }
    }

    @Test fun dedicatedEditingKeysAreConsumedInSearchEvenAcrossExit() = withEditor { activity ->
        openExpressions()
        DeviceTouch.tapVisible { labelled(UiR.string.expression_search_input) }
        await { panel()?.isSearchEditing == true }
        onMain {
            val ime = inputService()
            val presses = listOf(KeyEvent.KEYCODE_CUT, KeyEvent.KEYCODE_COPY, KeyEvent.KEYCODE_PASTE,
                KeyEvent.KEYCODE_CLEAR, KeyEvent.KEYCODE_INSERT).map(::physicalKey)
            for (press in presses) assertTrue(ime.onKeyDown(press.keyCode, press))
            assertTrue(checkNotNull(panel()).navigateBack())
            for (press in presses) {
                assertTrue(ime.onKeyDown(press.keyCode, KeyEvent.changeTimeRepeat(press, SystemClock.uptimeMillis(), 1)))
                assertTrue(ime.onKeyUp(press.keyCode, KeyEvent.changeAction(press, KeyEvent.ACTION_UP)))
            }
            assertTrue(activity.editor.text.isEmpty())
        }
    }

    @Test fun hardwareKeysEditOnlyTheSearchDraft() = withEditor { activity ->
        openExpressions()
        DeviceTouch.tapVisible { labelled(UiR.string.expression_search_input) }
        await { panel()?.isSearchEditing == true }
        shell("input keyevent KEYCODE_N KEYCODE_I KEYCODE_ENTER")
        await { (labelled(UiR.string.expression_search_input) as TextView).text.toString() == "ni" }
        shell("input keyevent KEYCODE_DEL")
        await { (labelled(UiR.string.expression_search_input) as TextView).text.toString() == "n" }
        onMain { assertTrue(activity.editor.text.isEmpty()) }
    }

    @Suppress("DEPRECATION")
    @Test fun lostShapeAndExpressionReceiptsRetireTheOriginalActions() = withEditor {
        val service = onMain { inputService() }
        val ime = onMain { service.onCreateInputMethodInterface() }
        val original = onMain { checkNotNull(service.currentInputConnection) }
        val info = onMain { checkNotNull(service.currentInputEditorInfo) }
        val history = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph.emojiHistory
        val before = history.recent()
        var attempts = 0
        var writes = 0
        val editor = object : InputConnectionWrapper(original, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (++attempts % 2 == 1) return false
                writes++
                throw IllegalStateException()
            }
        }
        try {
            onMain { ime.restartInput(editor, info) }
            openShapeQuery()
            onMain { checkNotNull(shapeChoice("青")).performClick() }
            awaitShapeChoice("青", "清")
            onMain {
                val cell = checkNotNull(shapeChoice("清"))
                cell.performClick()
                assertTrue(checkNotNull(panel()).isShapeLookupOpen)
                cell.performClick()
                assertFalse(checkNotNull(panel()).isShapeLookupOpen)
                cell.performClick()
                assertEquals(2, attempts)
            }
            openExpressions()
            await { EmojiCatalog.find("😀") != null && panel()?.expressionRevision != null }
            onMain {
                val keyboard = checkNotNull(panel())
                val entry = checkNotNull(EmojiCatalog.find(if (before.firstOrNull() == "😀") "😃" else "😀"))
                keyboard.onEmojiSelected(entry)
                assertNotNull(keyboard.expressionRevision)
                keyboard.onEmojiSelected(entry)
                assertNull(keyboard.expressionRevision)
                keyboard.onEmojiSelected(entry)
                assertEquals(4, attempts)
                assertEquals(2, writes)
            }
            instrumentation.waitForIdleSync()
            assertTrue(before == history.recent())
        } finally {
            onMain { ime.restartInput(original, info) }
        }
    }

    @Suppress("DEPRECATION")
    @Test fun nestedEmojiSelectionCannotRepeatAWriteButLaterTapsStillWork() = withEditor { activity ->
        val service = onMain { inputService() }
        val ime = onMain { service.onCreateInputMethodInterface() }
        val original = onMain { checkNotNull(service.currentInputConnection) }
        val info = onMain { checkNotNull(service.currentInputEditorInfo) }
        var attempts = 0
        val editor = object : InputConnectionWrapper(original, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                assertTrue(text.toString() == "😀")
                if (++attempts == 1) {
                    checkNotNull(panel()).onEmojiSelected(checkNotNull(EmojiCatalog.find("😀")))
                    return false
                }
                return true
            }
        }
        try {
            onMain { ime.restartInput(editor, info) }
            openExpressions()
            await { EmojiCatalog.find("😀") != null && panel()?.expressionRevision != null }
            onMain {
                val keyboard = checkNotNull(panel())
                val entry = checkNotNull(EmojiCatalog.find("😀"))
                keyboard.onEmojiSelected(entry)
                assertEquals(1, attempts)
                keyboard.onEmojiSelected(entry)
                keyboard.onEmojiSelected(entry)
                assertEquals(3, attempts)
                assertTrue(activity.editor.text.isEmpty())
            }
        } finally {
            onMain { ime.restartInput(original, info) }
        }
    }

    @Test fun onlyAFreshEmojiTapAfterPanelResetReachesTheEditor() = withEditor { activity ->
        openExpressions()
        val keyboard = onMain { checkNotNull(panel()) }
        val review = onMain { keyboard.onUserInteraction }
        fun smile(): View? {
            val entry = EmojiCatalog.find("😀") ?: return null
            val locale = keyboard.resources.configuration.locales[0]
            val label = if (locale.language == "zh") entry.name else entry.englishName
            val grid = views(keyboard).filterIsInstance<EmojiPanelView>().single().let(::views)
                .filterIsInstance<RecyclerView>().single()
            return views(grid).firstOrNull { it.isShown && it.isEnabled && it.contentDescription == label }
        }
        await { smile() != null }
        var reset = false
        try {
            onMain {
                keyboard.onUserInteraction = {
                    review()
                    keyboard.clearExpressionSession()
                    reset = true
                }
            }
            DeviceTouch.tapVisible { checkNotNull(smile()) }
            await { reset && smile() != null }
            onMain { assertTrue(activity.editor.text.isEmpty()) }
        } finally { onMain { keyboard.onUserInteraction = review } }
        DeviceTouch.tapVisible { checkNotNull(smile()) }
        await { activity.editor.text.toString() == "😀" }
        instrumentation.waitForIdleSync()
        onMain { assertEquals("😀", activity.editor.text.toString()) }
    }

    @Test fun realSearchConvertsChineseWithoutWritingIntoTheExternalEditorAndClearsOnSessionChange() = withEditor { activity ->
        openExpressions()
        DeviceTouch.tapVisible { labelled(UiR.string.expression_search_input) }
        await { panel()?.isSearchEditing == true }
        val english = onMain { keys().filterIsInstance<TextView>().any { it.text.toString() == "En" } }
        if (english) DeviceTouch.tapVisible { keys().filterIsInstance<TextView>().first { it.text.toString() == "En" } }
        for (letter in "nihao") DeviceTouch.tapVisible {
            views(checkNotNull(panel())).filterIsInstance<KeyboardPanel>().flatMap(::views).filterIsInstance<TextView>()
                .first { it.isShown && it.text.toString() == letter.toString() }
        }
        await { views(checkNotNull(panel())).any {
            it.isShown && it.contentDescription == it.context.getString(UiR.string.candidate_description, "你好")
        } }
        DeviceTouch.tap { views(checkNotNull(panel())).first {
            it.isShown && it.contentDescription == it.context.getString(UiR.string.candidate_description, "你好")
        } }
        await { (labelled(UiR.string.expression_search_input) as TextView).text.toString() == "你好" }
        onMain { assertTrue("Search must never compose or commit into the host editor", activity.editor.text.isEmpty()) }
        DeviceTouch.tapVisible { labelled(UiR.string.expression_close_search) }
        await { panel()?.isSearchEditing == false }
        DeviceTouch.tapVisible { labelled(UiR.string.expression_search) }
        await { panel()?.isSearchEditing == true }
        await { (labelled(UiR.string.expression_search_input) as TextView).text.toString() != "你好" }
        DeviceTouch.tapVisible { views(checkNotNull(panel())).filterIsInstance<KeyboardPanel>().flatMap(::views)
            .filterIsInstance<TextView>().first { it.isShown && it.text.toString() == "n" } }
        onMain { activity.getSystemService(InputMethodManager::class.java).restartInput(activity.editor) }
        await { panel()?.isSearchEditing == false }
        onMain { assertTrue(activity.editor.text.isEmpty()) }
        openExpressions()
        DeviceTouch.tapVisible { labelled(UiR.string.expression_search_input) }
        await { panel()?.isSearchEditing == true }
        onMain {
            assertEquals(labelled(UiR.string.expression_search_input).context.getString(UiR.string.expression_search_hint),
                (labelled(UiR.string.expression_search_input) as TextView).text.toString())
        }
    }

    @Test fun realHandwritingFullscreenGrowsTheImeWindowAndReturnsToItsOriginalSize() = withEditor { activity ->
        // The 1.5x growth assertion needs a tall window. A short window is tested against its exact bounds below.
        orientEditor(activity, landscape = false)
        openToolsIfNeeded()
        val sizes = mutableListOf<String>()
        var layouts = 0
        onMain {
            checkNotNull(panel()).addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                layouts++
                if (sizes.size < 24) sizes += "${view.height}/${(view.parent as View).height}"
            }
            labelled(UiR.string.handwriting_open).performClick()
        }
        dismissHandwritingSetupIfNeeded()
        SystemClock.sleep(500)
        onMain { assertTrue("Handwriting layout must settle: $layouts $sizes", layouts < 10) }
        val imePanel = onMain { checkNotNull(panel()) }
        val compact = onMain { imePanel.height }
        DeviceTouch.tapVisible { labelled(UiR.string.handwriting_fullscreen) }
        var fullscreenGeometry = "not sampled"
        await(message = { "Fullscreen panel did not expand: compact=$compact, geometry=$fullscreenGeometry" }) {
            val current = panel()
            fullscreenGeometry = current?.let {
                "${it.height}/${it.rootView.height}/expanded=${it.isPanelExpanded}/handwriting=${it.isHandwritingOpen}"
            } ?: "panel detached; oldAttached=${imePanel.isAttachedToWindow}, oldShown=${imePanel.isShown}, " +
                "oldExpanded=${imePanel.isPanelExpanded}, oldHeight=${imePanel.height}, oldRoot=${imePanel.rootView.height}"
            current?.height?.let { it > compact * 1.5f } == true
        }
        onMain {
            val panel = checkNotNull(panel())
            assertTrue("Fullscreen must fill the available IME window: $fullscreenGeometry",
                panel.height >= panel.rootView.height * 0.8f)
        }
        DeviceTouch.tapVisible { labelled(UiR.string.handwriting_exit_fullscreen) }
        await { panel()?.height == compact }
    }

    @Test fun landscapeHandwritingFillsTheSafeWindowAndRestoresTheCanvas() = withEditor(landscape = true) { activity ->
        orientEditor(activity, landscape = true)
        openToolsIfNeeded()
        onMain { labelled(UiR.string.handwriting_open).performClick() }
        dismissHandwritingSetupIfNeeded()
        instrumentation.waitForIdleSync()
        fun canvas() = labelled(UiR.string.handwriting_canvas)
        val compact = onMain { checkNotNull(panel()).height }
        val compactCanvas = onMain { canvas().height }
        assertTrue(compactCanvas > 0)
        DeviceTouch.tapVisible { labelled(UiR.string.handwriting_fullscreen) }
        await { panel()?.let { it.isPanelExpanded && it.isHandwritingOpen && !it.isLayoutRequested } == true }
        instrumentation.waitForIdleSync()
        onMain {
            val panel = checkNotNull(panel())
            val bars = WindowInsetsCompat.toWindowInsetsCompat(checkNotNull(panel.rootWindowInsets), panel)
                .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val origin = IntArray(2).also(panel::getLocationInWindow)
            assertEquals("Fullscreen top", bars.top, origin[1])
            assertEquals("Fullscreen bottom", panel.rootView.height - bars.bottom, origin[1] + panel.height)
            assertEquals("Fullscreen width", panel.rootView.width - bars.left - bars.right, panel.width)
            assertEquals("The canvas should receive all extra height", compactCanvas + panel.height - compact, canvas().height)
        }
        DeviceTouch.tapVisible { labelled(UiR.string.handwriting_exit_fullscreen) }
        await { panel()?.let { !it.isPanelExpanded && it.height == compact && canvas().height == compactCanvas } == true }
    }

    private fun dismissHandwritingSetupIfNeeded() {
        if (!BuildConfig.LITE_RESOURCES) return
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        val status = graph.publicResources.status(PublicResourceCatalog.HANDWRITING_ID)
        if (status.available && status.enabled) return
        // An outside tap dismisses the setup dialog and never reaches the fullscreen control.
        fun prompt() = WindowInspector.getGlobalWindowViews().firstOrNull {
            it.isShown && it.findViewById<TextView>(android.R.id.message)?.text?.toString() ==
                it.context.getString(R.string.feature_setup_handwriting_message)
        }
        await { prompt() != null }
        DeviceTouch.tapVisible { checkNotNull(prompt()).findViewById(android.R.id.button2) }
        await { prompt() == null }
    }

    private fun orientEditor(activity: InputFixtureActivity, landscape: Boolean) {
        val requested = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        val expected = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        onMain { activity.requestedOrientation = requested }
        val ready = activity.initialKeyboardReady { panel() != null }
        // Resources can change orientation before Android replaces the old input view.
        var previous: ZeroInputView? = null
        var stableSince = 0L
        await {
            val decor = activity.window.decorView
            val current = panel()?.takeIf {
                it.resources.configuration.orientation == expected && !it.isLayoutRequested &&
                    it.isAttachedToWindow && it.width > 0 && (decor.width > decor.height) == landscape
            }
            val now = SystemClock.uptimeMillis()
            if (current !== previous) stableSince = now
            previous = current
            ready() && current != null && now - stableSince >= 300
        }
        instrumentation.waitForIdleSync()
    }

    private fun withEditor(landscape: Boolean = false, action: (InputFixtureActivity) -> Unit) {
        val original = shell("settings get secure default_input_method").trim()
        val settings = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph.settings
        val language = settings.lastLanguage
        val placement = settings.keyboardPlacement(landscape)
        var activity: InputFixtureActivity? = null
        try {
            onMain { settings.lastLanguage = InputLanguage.CHINESE; settings.saveKeyboardPlacement(landscape, KeyboardPlacement()) }
            shell("ime enable dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService")
            shell("ime set dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService")
            activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as InputFixtureActivity
            ClipboardDeviceTestSupport.showFixtureKeyboard(activity)
            await { panel() != null }
            action(activity)
        } finally {
            activity?.let { onMain { it.finish() } }
            if (original.isNotBlank() && original != "null") shell("ime set $original")
            onMain { settings.lastLanguage = language; settings.saveKeyboardPlacement(landscape, placement) }
        }
    }

    private fun panel() = WindowInspector.getGlobalWindowViews().flatMap(::views).filterIsInstance<ZeroInputView>().firstOrNull { it.isShown }
    private fun keys() = views(checkNotNull(panel())).filterIsInstance<KeyboardPanel>().flatMap(::views).filter { it.isShown }
    private fun openExpressions() {
        openToolsIfNeeded()
        // The expanded tools row can be wider than the IME. Reveal the button before the real tap.
        onMain {
            val button = labelled(UiR.string.expression_smileys)
            val scroll = (button.parent as View).parent as HorizontalScrollView
            scroll.scrollTo((button.left + button.width / 2 - scroll.width / 2).coerceAtLeast(0), 0)
        }
        DeviceTouch.tapVisible { labelled(UiR.string.expression_smileys) }
    }
    private fun openToolsIfNeeded() {
        if (onMain { views(checkNotNull(panel())).any { it.isShown && it.contentDescription == it.context.getString(UiR.string.keyboard_tools) } }) {
            DeviceTouch.tapVisible { labelled(UiR.string.keyboard_tools) }
        }
    }
    private fun labelled(id: Int) = views(checkNotNull(panel())).first {
        it.isShown && it.contentDescription == it.context.getString(id)
    }
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun await(
        message: () -> String = { "Public internal-input fixture did not reach the expected state" },
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(50)
        }
        fail(message())
    }
    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }
    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { reader -> reader.readText() }
    }
}
