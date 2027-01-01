package dev.zeroinput.ime

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import dev.zeroinput.engine.api.ChineseKeyboardLayout
import dev.zeroinput.engine.api.EngineCapability
import dev.zeroinput.engine.api.EngineDescriptor
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.core.EditorInputOptions
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.input.ShapeLookup
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.KeyboardPanel
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import dev.zeroinput.ime.ui.R as UiR

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class KeyboardReportedBugsTest {
    private val ordinarySession = InputSessionState(privacy = dev.zeroinput.ime.core.privacy.SessionPrivacy(
        false, true, true, dev.zeroinput.ime.core.privacy.PrivacyReason.NONE))

    @Test fun deviceResultsStayScrollableOnlyInTheOriginalTaskPanel() = withActivity { activity ->
        val panel = ZeroInputView(activity)
        activity.setContentView(panel)
        try {
            panel.renderSession(ordinarySession)
            panel.renderAiFeatureEnabled(true)
            for (length in listOf(12, dev.zeroinput.ai.api.DeviceAgentLimits.MAX_MESSAGE_CHARS)) {
                key(panel, UiR.string.ai_open).performClick()
                panel.setAiDeviceAgentMode(true)
                val answer = if (length == 12) "one\ntwo\nlast" else "x\n".repeat(length / 2)
                panel.renderAiDeviceResult(answer)
                fun measure(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
                panel.measure(measure(720), measure(900))
                panel.layout(0, 0, 720, 900)
                val result = descendants(panel).filterIsInstance<TextView>().single { it.isShown && it.text == answer }
                val scroll = result.parent as android.widget.ScrollView
                assertTrue(scroll.height > 0)
                if (length > 12) assertTrue(scroll.canScrollVertically(1))
                assertFalse(result.isSaveEnabled)
                assertFalse(result.isTextSelectable)
                assertFalse(panel.isAiEditing)
                assertFalse(panel.findViewById<View>(UiR.id.ai_insert_result).isShown)
                if (length == 12) panel.returnToKeyboard() else panel.startEditor(EditorInputOptions())
                assertTrue(result.text.isEmpty())
                panel.renderAiDeviceResult(answer)
                assertTrue(result.text.isEmpty())
            }
        } finally { panel.release() }
    }

    @Test fun deviceModeRejectsSelectionCommandsEvenWhenTheMenuWasCreatedInChat() = withActivity { activity ->
        val panel = ZeroInputView(activity)
        activity.setContentView(panel)
        try {
            panel.renderSession(ordinarySession)
            panel.renderAiFeatureEnabled(true)
            key(panel, UiR.string.ai_open).performClick()
            val draft = panel.findViewById<TextView>(UiR.id.ai_draft_text)
            val callback = requireNotNull(draft.customSelectionActionModeCallback)
            val mode = requireNotNull(activity.startActionMode(callback))
            val item = mode.menu.getItem(0)
            assertEquals(activity.getString(UiR.string.ai_use_selection), item.title.toString())
            panel.setAiDeviceAgentMode(true)
            panel.renderAiDeviceAgentDraft("test", ordinarySession)
            android.text.Selection.setSelection(draft.text as android.text.Spannable, 0, 2)
            panel.onAiUseDraftSelection = { _, _, _ -> error("Selected device text reached chat") }
            assertFalse(callback.onActionItemClicked(mode, item))
            callback.onPrepareActionMode(mode, mode.menu)
            assertEquals(0, mode.menu.size())
            assertFalse(callback.onCreateActionMode(mode, mode.menu))
            mode.finish()
        } finally { panel.release() }
    }


    @Test fun shapeLookupOnlyExposesLettersAndDeletionAndRestoresOrdinaryLayout() = withActivity { activity ->
        val panel = ZeroInputView(activity)
        activity.setContentView(panel)
        try {
            val edits = mutableListOf<KeyboardAction>()
            panel.onShapeAction = { edits += it }
            panel.onKeyboardAction = { error("Query reached the host") }
            key(panel, UiR.string.shape_open).performClick()
            val keyboard = descendants(panel).filterIsInstance<KeyboardPanel>().single()
            val keys = descendants(keyboard).filterIsInstance<TextView>()
            assertEquals(27, keys.size)
            val letters = keys.filter { it.text.toString() in ('a'..'z').map(Char::toString) }
            assertEquals(26, letters.size)
            assertFalse(letters.any { it.isLongClickable })
            letters.first().performClick()
            key(keyboard, UiR.string.key_backspace).performClick()
            assertEquals(listOf(KeyboardAction.Text("q"), KeyboardAction.Backspace), edits)
            panel.returnToKeyboard()
            assertTrue(key(keyboard, UiR.string.key_symbols).isShown)
        } finally { panel.release() }
    }

    @Test fun leavingSearchRestoresThePreeditBeforeTheNextEnterOrApostrophe() = withActivity { activity ->
        val panel = ZeroInputView(activity)
        activity.setContentView(panel)
        try {
            panel.startEditor(EditorInputOptions(enterAction = dev.zeroinput.ime.core.EnterAction.SEND))
            val edits = mutableListOf<KeyboardAction>()
            panel.onKeyboardAction = { edits += it }
            panel.renderSession(ordinarySession.copy(snapshot = dev.zeroinput.engine.api.EngineSnapshot("ni", "ni")))
            key(panel, UiR.string.expression_smileys).performClick()
            key(panel, UiR.string.expression_search).performClick()
            assertTrue(panel.isSearchEditing)
            panel.returnToKeyboard()
            val keyboard = descendants(panel).filterIsInstance<KeyboardPanel>().single()
            assertTrue(key(keyboard, UiR.string.key_enter).isShown)
            assertTrue(edits.isEmpty())
            key(keyboard, UiR.string.key_symbols).performClick()
            descendants(keyboard).single { it.contentDescription == "'" }.performClick()
            assertEquals(listOf(KeyboardAction.Text("'")), edits)
        } finally { panel.release() }
    }

    @Test fun onlyEditingAiDraftOffersLanguageSwitchAndRestoresComposingApostrophe() = withActivity { activity ->
        val panel = ZeroInputView(activity)
        activity.setContentView(panel)
        try {
            val edits = mutableListOf<KeyboardAction>()
            panel.onAiDraftChanged = { edits += it }
            panel.applyAppearance(dev.zeroinput.ime.ui.KeyboardAppearance(toolbar =
                dev.zeroinput.ime.ui.ToolbarLayout(order = dev.zeroinput.ime.ui.ToolbarAction.entries.reversed())))
            panel.renderSession(ordinarySession)
            panel.renderAiFeatureEnabled(true)
            key(panel, UiR.string.ai_open).performClick()
            assertTrue(panel.isAiEditing)
            panel.renderAiDraft("", ordinarySession.copy(snapshot = dev.zeroinput.engine.api.EngineSnapshot("ni", "ni")), "ni")
            fun tap(id: Int) = descendants(panel).filterIsInstance<TextView>().first {
                it.isShown && it.text.toString() == activity.getString(id)
            }.performClick()
            tap(UiR.string.ai_read)
            key(panel, UiR.string.keyboard_tools).performClick()
            assertFalse(key(panel, UiR.string.language_switch).isShown)
            tap(UiR.string.ai_edit)
            val keyboard = descendants(panel).filterIsInstance<KeyboardPanel>().single()
            key(keyboard, UiR.string.key_symbols).performClick()
            descendants(keyboard).single { it.contentDescription == "'" }.performClick()
            assertEquals(listOf(KeyboardAction.Text("'")), edits)
            key(panel, UiR.string.keyboard_tools).performClick()
            val language = key(panel, UiR.string.language_switch)
            assertTrue(language.isShown)
            language.performClick()
            assertEquals(KeyboardAction.SwitchLanguage, edits.last())
        } finally { panel.release() }
    }

    @Test fun heldEnterCannotSendAfterAnotherKeyFinishesComposition() = withActivity { activity ->
        val panel = KeyboardPanel(activity)
        activity.setContentView(panel)
        val actions = mutableListOf<KeyboardAction>()
        panel.onAction = { actions += it }
        val now = SystemClock.uptimeMillis()
        fun View.touch(action: Int) {
            val event = MotionEvent.obtain(now, now, action, 12f, 12f, 0)
            try { dispatchTouchEvent(event) } finally { event.recycle() }
        }
        for (action in dev.zeroinput.ime.core.EnterAction.entries) {
            panel.startEditor(EditorInputOptions(enterAction = action))
            panel.setComposing(true)
            val enter = key(panel, UiR.string.key_enter)
            val space = key(panel, UiR.string.key_space)
            for (view in listOf(enter, space)) {
                view.layout(0, 0, 100, 80)
                view.touch(MotionEvent.ACTION_DOWN)
            }
            panel.setComposing(false)
            enter.touch(MotionEvent.ACTION_UP)
            space.touch(MotionEvent.ACTION_UP)
            assertEquals(listOf(KeyboardAction.Space), actions)
            enter.touch(MotionEvent.ACTION_DOWN)
            enter.touch(MotionEvent.ACTION_UP)
            assertEquals(listOf(KeyboardAction.Space, KeyboardAction.Enter), actions)
            actions.clear()
        }
    }

    @Test fun physicalDeleteAndConfirmationKeysRespectPendingAndRejectedHandwriting() = withActivity { activity ->
        val panel = ZeroInputView(activity)
        activity.setContentView(panel)
        try {
            val edits = mutableListOf<KeyboardAction>()
            val router = HardwareKeyRouter(panel::dispatchKeyboardAction)
            panel.onKeyboardAction = { edits += it }
            panel.onCancelHardwareKeys = router::cancel
            key(panel, UiR.string.handwriting_open).performClick()
            assertTrue(panel.isHandwritingOpen)
            var strokes = 0
            panel.onHandwritingStrokesChanged = { strokes = it.size }
            val canvas = key(panel, UiR.string.handwriting_canvas)
            canvas.layout(0, 0, 400, 200)
            fun stroke() {
                val now = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(now, now, action, 80f, 60f, 0)
                    try { canvas.dispatchTouchEvent(event) } finally { event.recycle() }
                }
            }
            fun press(code: Int, held: Boolean = false) {
                val event = KeyEvent(KeyEvent.ACTION_DOWN, code)
                assertTrue(router.down(event, true, panel.hasIsolatedHardwareTarget, false))
                if (held) assertTrue(router.down(KeyEvent.changeTimeRepeat(event, event.downTime + 50, 1),
                    true, panel.hasIsolatedHardwareTarget, false))
                assertEquals(HardwareKeyRouter.Release.CONSUME, router.up(KeyEvent.changeAction(event, KeyEvent.ACTION_UP)))
            }
            stroke()
            stroke()
            assertEquals(2, strokes)
            press(KeyEvent.KEYCODE_DEL)
            assertEquals(1, strokes)
            press(KeyEvent.KEYCODE_ENTER)
            press(KeyEvent.KEYCODE_SPACE)
            assertTrue(edits.isEmpty())
            panel.renderHandwritingCandidates(listOf("十"))
            var attempts = 0
            panel.onHandwritingCandidateSelected = {
                if (++attempts == 1) CommitTextResult.REJECTED else CommitTextResult.ACCEPTED
            }
            press(KeyEvent.KEYCODE_ENTER)
            assertTrue(edits.isEmpty())
            assertEquals(1, strokes)
            press(KeyEvent.KEYCODE_SPACE, held = true)
            assertEquals(2, attempts)
            assertEquals(0, strokes)
            assertEquals(listOf(KeyboardAction.Space), edits)
            stroke()
            press(KeyEvent.KEYCODE_DEL, held = true)
            assertEquals(0, strokes)
            press(KeyEvent.KEYCODE_DEL)
            press(KeyEvent.KEYCODE_NUMPAD_ENTER)
            assertEquals(listOf(KeyboardAction.Space, KeyboardAction.Backspace, KeyboardAction.Enter), edits)
        } finally { panel.release() }
    }

    @Test fun punctuationLabelsFollowTheRunningEngineAcrossLayoutsAndWarmup() = withActivity { activity ->
        val panel = ZeroInputView(activity)
        activity.setContentView(panel)
        try {
            fun render(capable: Boolean) {
                val capabilities = setOf(EngineCapability.NINE_KEY_PINYIN) +
                    if (capable) setOf(EngineCapability.PUNCTUATION_MODE) else emptySet()
                panel.renderSession(InputSessionState(engineDescriptor = EngineDescriptor("test", "test", "1",
                    setOf(InputLanguage.CHINESE), isFallback = !capable, capabilities = capabilities)))
            }
            fun labels() = listOf(UiR.string.key_comma, UiR.string.key_period).map { (key(panel, it) as TextView).text.toString() }
            for (layout in ChineseKeyboardLayout.entries) {
                panel.renderActiveLayout(layout, chinesePunctuation = true)
                render(false)
                assertEquals(listOf(",", "."), labels())
                render(true)
                assertEquals(listOf("，", "。"), labels())
                panel.renderActiveLayout(layout, chinesePunctuation = false)
                assertEquals(listOf(",", "."), labels())
                if (layout == ChineseKeyboardLayout.FULL) {
                    var action: KeyboardAction? = null
                    panel.onKeyboardAction = { action = it }
                    key(panel, UiR.string.key_shift).performClick()
                    key(panel, UiR.string.key_period).performClick()
                    assertEquals(KeyboardAction.LiteralText("."), action)
                }
            }
        } finally { panel.release() }
    }

    @Test fun languageLongPressUsesTheLocalizedCurrentPrivacyDescription() = withActivity { activity ->
        for (locale in listOf(java.util.Locale.ENGLISH, java.util.Locale.SIMPLIFIED_CHINESE)) {
            val config = android.content.res.Configuration(activity.resources.configuration).apply { setLocale(locale) }
            val context = android.view.ContextThemeWrapper(activity.createConfigurationContext(config), R.style.Theme_ZeroInput)
            val panel = ZeroInputView(context)
            try {
                val language = key(panel, UiR.string.language_switch)
                language.performLongClick()
                assertEquals(context.getString(UiR.string.language_switch),
                    org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
                panel.renderSession(dev.zeroinput.ime.core.InputSessionState(privacy =
                    dev.zeroinput.ime.core.privacy.SessionPrivacy(true, false, false,
                        dev.zeroinput.ime.core.privacy.PrivacyReason.PASSWORD_FIELD)))
                language.performLongClick()
                assertEquals(context.getString(UiR.string.language_sensitive_protection),
                    org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
            } finally { panel.release() }
        }
    }

    @Test fun visibleGroupSelectorJumpsToMathematics() = withActivity { activity ->
        val panel = KeyboardPanel(activity)
        activity.setContentView(panel)
        key(panel, UiR.string.key_symbols).performClick()
        key(panel, UiR.string.symbol_groups).performClick()
        val popup = org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu()
        assertNotNull(popup)
        assertEquals(13, popup.menu.size())
        val mathematics = (0 until popup.menu.size()).map(popup.menu::getItem)
            .single { it.title == activity.getString(UiR.string.symbol_group_math) }
        popup.menu.performIdentifierAction(mathematics.itemId, 0)
        assertTrue(descendants(panel).filterIsInstance<TextView>().any { it.text.toString() == "∫" })
    }

    @Test fun englishPunctuationKeepsItsEngineRoute() = withActivity { activity ->
        val panel = KeyboardPanel(activity)
        panel.setLanguage(dev.zeroinput.engine.api.InputLanguage.ENGLISH)
        var action: KeyboardAction? = null
        panel.onAction = { action = it }
        key(panel, UiR.string.key_comma).performClick()
        assertEquals(KeyboardAction.Text(","), action)
    }

    @Test fun chineseShiftCommitsLiteralHalfWidthPunctuation() = withActivity { activity ->
        val panel = KeyboardPanel(activity)
        var action: KeyboardAction? = null
        panel.onAction = { action = it }
        key(panel, UiR.string.key_shift).performClick()
        assertEquals(",", (key(panel, UiR.string.key_comma) as TextView).text.toString())
        key(panel, UiR.string.key_comma).performClick()
        assertEquals(KeyboardAction.LiteralText(","), action)
        assertEquals("，", (key(panel, UiR.string.key_comma) as TextView).text.toString())
    }

    @Test fun symbolsCanBrowseBeyondTwoPagesAndSwipeWithoutCommitting() = withActivity { activity ->
        val panel = KeyboardPanel(activity)
        activity.setContentView(panel)
        panel.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
        panel.layout(0, 0, 600, 300)
        var commits = 0
        panel.onAction = { commits++ }
        key(panel, UiR.string.key_symbols).performClick()
        fun labels() = descendants(panel).filterIsInstance<TextView>().map { it.text.toString() }
        val first = labels()
        key(panel, UiR.string.key_more_symbols).performClick()
        val second = labels()
        key(panel, UiR.string.key_previous_symbols).performClick()
        assertEquals(first, labels())
        key(panel, UiR.string.key_more_symbols).performClick()
        assertEquals(second, labels())
        swipe(panel, -1)
        assertNotEquals(first, labels())
        assertNotEquals(second, labels())
        swipe(panel, 1)
        assertEquals(second, labels())
        assertEquals(0, commits)
        val pages = mutableSetOf<List<String>>()
        repeat(60) {
            pages += labels()
            key(panel, UiR.string.key_more_symbols).performClick()
        }
        assertTrue(pages.size >= 30)
        assertTrue(pages.flatten().containsAll(listOf("【", "∫", "→", "℃", "ǜ")))
        key(panel, UiR.string.key_numbers).performClick()
        assertTrue(labels().containsAll(listOf("1", "2", "3")))
    }

    @Test fun resettingTheEditorCannotOverwriteAReopenedShapeQuery() = withActivity { activity ->
        val panel = ZeroInputView(activity)
        activity.setContentView(panel)
        val lookup = ShapeLookup(activity.assets, Handler(Looper.getMainLooper())) { _, _, _ ->
            error("Opening a query must not commit")
        }
        try {
            val open = key(panel, UiR.string.shape_open)
            var restart = true
            panel.onShapeVisibilityChanged = { visible ->
                if (!visible) lookup.hide() else lookup.open(panel) {
                    if (restart) {
                        restart = false
                        panel.returnToKeyboard()
                        open.performClick()
                        lookup.type(KeyboardAction.Text("q"))
                    }
                }
            }
            open.performClick()
            assertTrue(panel.isShapeLookupOpen)
            assertTrue("The newer query should still be editable", key(panel, UiR.string.shape_reset).isShown)
            lookup.type(KeyboardAction.Backspace)
            assertFalse(key(panel, UiR.string.shape_reset).isShown)
        } finally {
            panel.release()
            lookup.close()
        }
    }

    @Test fun rejectedShapeDeliveryCannotRestoreAnAlreadyFinishedTaskHandle() = withActivity { activity ->
        val owner = android.os.HandlerThread("public-shape-owner").apply { start() }
        val handler = Handler(owner.looper)
        owner.quit()
        owner.join(5_000)
        val panel = ZeroInputView(activity)
        activity.setContentView(panel)
        val lookup = ShapeLookup(activity.assets, handler) { _, _, _ -> error("Must not commit") }
        val workerField = ShapeLookup::class.java.getDeclaredField("worker").apply { isAccessible = true }
        val originalWorker = workerField.get(lookup) as java.util.concurrent.ExecutorService
        // Execute before execute() returns to exercise the handle publication boundary deterministically.
        val immediateWorker = object : java.util.concurrent.AbstractExecutorService() {
            override fun execute(command: Runnable) = command.run()
            override fun shutdown() = Unit
            override fun shutdownNow() = mutableListOf<Runnable>()
            override fun isShutdown() = false
            override fun isTerminated() = false
            override fun awaitTermination(timeout: Long, unit: java.util.concurrent.TimeUnit) = true
        }
        workerField.set(lookup, immediateWorker)
        try {
            panel.onShapeVisibilityChanged = { visible -> if (visible) lookup.open(panel) {} else lookup.hide() }
            key(panel, UiR.string.shape_open).performClick()
            lookup.type(KeyboardAction.Text("q"))

            val taskField = ShapeLookup::class.java.getDeclaredField("task").apply { isAccessible = true }
            val task = taskField.get(lookup) as java.util.concurrent.atomic.AtomicReference<*>
            assertNull(task.get())
            assertTrue(panel.isShapeLookupOpen)
        } finally {
            panel.release()
            lookup.close()
            originalWorker.shutdownNow()
        }
    }

    @Test fun privateCopyMovesFromPrimaryToolbarToMoreTools() = withActivity { activity ->
        val panel = ZeroInputView(activity)
        activity.setContentView(panel)
        panel.renderCopySelectionAvailable(true)
        val copy = key(panel, UiR.string.secure_clipboard_copy_selection)
        val shape = key(panel, UiR.string.shape_open)
        assertFalse(copy.isShown)
        assertTrue(shape.isShown)
        key(panel, UiR.string.keyboard_tools).performClick()
        assertTrue(copy.isShown)
        assertFalse(shape.isShown)
        assertTrue(copy is ImageButton)
        val touchTarget = (48 * panel.resources.displayMetrics.density).toInt()
        assertEquals(touchTarget, copy.layoutParams.width)
        assertEquals(touchTarget, copy.layoutParams.height)
        var requests = 0
        panel.onCopySelectionRequested = { requests++ }
        copy.performClick()
        assertEquals(1, requests)
        panel.renderCopySelectionAvailable(false)
        assertFalse(copy.isShown)
        panel.release()
    }

    @Test fun letterAlternativesUseSymbolPairingAndConsumeOnlyOneShotShift() = withActivity { activity ->
        val panel = KeyboardPanel(activity)
        activity.setContentView(panel)
        val actions = mutableListOf<KeyboardAction>()
        panel.onAction = { actions += it }
        fun letter(text: String) = descendants(panel).filterIsInstance<TextView>().single { it.text.toString() == text }
        for (language in InputLanguage.entries) {
            panel.setLanguage(language)
            for (paired in listOf(true, false)) {
                panel.setPairedSymbolsEnabled(paired)
                val opening = if (paired) KeyboardAction.PairedText("(", ")") else KeyboardAction.LiteralText("(")
                for (locked in listOf(false, true)) {
                    panel.startEditor(EditorInputOptions())
                    val shift = key(panel, UiR.string.key_shift)
                    if (locked) shift.performLongClick() else shift.performClick()
                    assertTrue(letter("K").performLongClick())
                    val popup = checkNotNull(shadowOf(activity.application).latestPopupWindow)
                    val choice = descendants(popup.contentView).single { it.contentDescription == "(" }
                    assertTrue(choice.performClick())
                    assertEquals(opening, actions.single())
                    val next = if (locked) "A" else "a"
                    letter(next).performClick()
                    assertEquals(KeyboardAction.Text(next, capsLock = locked && language == InputLanguage.ENGLISH), actions.last())
                    letter("?123").performClick()
                    letter("(").performClick()
                    assertEquals(opening, actions.last())
                    actions.clear()
                }
            }
        }
    }

    @Test fun sentenceHintChangesTheActualLetterAndRespectsManualShift() = withActivity { activity ->
        val panel = KeyboardPanel(activity)
        activity.setContentView(panel)
        panel.setLanguage(dev.zeroinput.engine.api.InputLanguage.ENGLISH)
        var action: KeyboardAction? = null
        panel.onAction = { action = it }
        fun tapLetter(label: String) = descendants(panel).filterIsInstance<TextView>().single { it.text.toString() == label }.performClick()
        panel.applySentenceCase(true)
        tapLetter("H")
        assertEquals(KeyboardAction.Text("H"), action)
        tapLetter("i")
        assertEquals(KeyboardAction.Text("i"), action)
        panel.applySentenceCase(true)
        key(panel, UiR.string.key_shift).performClick()
        panel.applySentenceCase(true)
        tapLetter("a")
        assertEquals(KeyboardAction.Text("a"), action)
    }

    @Test fun compositionStartedOutsideThePanelConsumesOnlyAutomaticShift() = withActivity { activity ->
        val panel = KeyboardPanel(activity)
        activity.setContentView(panel)
        panel.setLanguage(dev.zeroinput.engine.api.InputLanguage.ENGLISH)
        val actions = mutableListOf<KeyboardAction>()
        panel.onAction = { actions += it }
        fun tap() = descendants(panel).filterIsInstance<TextView>().single {
            it.text.toString().equals("i", ignoreCase = true)
        }.performClick()
        panel.applySentenceCase(true)
        panel.setComposing(true)
        tap()
        panel.setComposing(false)
        key(panel, UiR.string.key_shift).performClick()
        panel.setComposing(true)
        tap()
        tap()
        panel.setComposing(false)
        key(panel, UiR.string.key_shift).performLongClick()
        panel.setComposing(true)
        tap()
        tap()
        assertEquals(listOf(KeyboardAction.Text("i"), KeyboardAction.Text("I"), KeyboardAction.Text("i"),
            KeyboardAction.Text("I", capsLock = true), KeyboardAction.Text("I", capsLock = true)), actions)
    }

    @Test fun closingExpressionSearchReturnsToBrowsingAndDropsTheDraft() = withActivity { activity ->
        val panel = dev.zeroinput.ime.ui.EmojiPanelView(activity)
        activity.setContentView(panel)
        key(panel, UiR.string.expression_search).performClick()
        panel.appendQuery("ab")
        panel.removeQueryCharacter()
        assertEquals("a", (key(panel, UiR.string.expression_search_input) as TextView).text.toString())
        key(panel, UiR.string.expression_close_search).performClick()
        assertFalse(panel.isSearchActive)
        key(panel, UiR.string.expression_search).performClick()
        assertEquals(activity.getString(UiR.string.expression_search_hint),
            (key(panel, UiR.string.expression_search_input) as TextView).text.toString())
    }

    private fun key(view: View, id: Int) = descendants(view).first { it.contentDescription == view.context.getString(id) }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    private fun swipe(view: View, direction: Int) {
        val now = SystemClock.uptimeMillis()
        val start = if (direction < 0) 500f else 100f
        for ((index, action) in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP).withIndex()) {
            val event = MotionEvent.obtain(now, now + index * 30L, action, start + direction * index * 180f, 60f, 0)
            try { view.dispatchTouchEvent(event) } finally { event.recycle() }
        }
    }

    private fun withActivity(block: (Activity) -> Unit) {
        val owner = Robolectric.buildActivity(Activity::class.java).setup()
        try { block(owner.get().apply { setTheme(R.style.Theme_ZeroInput) }) }
        finally { owner.pause().stop().destroy() }
    }
}
