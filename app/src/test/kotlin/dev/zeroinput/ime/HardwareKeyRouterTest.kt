package dev.zeroinput.ime

import android.app.Activity
import android.view.KeyEvent
import android.view.View
import dev.zeroinput.ime.HardwareKeyRouter.Release
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class HardwareKeyRouterTest {
    @Test fun enterAndKeypadEnterCannotRepeatFromCompositionIntoActionOrNewline() {
        val info = android.view.inputmethod.EditorInfo().apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        for (code in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            for (action in listOf(android.view.inputmethod.EditorInfo.IME_ACTION_SEND,
                android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH, android.view.inputmethod.EditorInfo.IME_ACTION_NONE)) {
                info.imeOptions = action
                val press = key(code)
                fun press(event: KeyEvent, composing: Boolean) =
                    router.down(event, true, false, false, allowsRepeatedNewline(info, composing))
                actions.clear()
                assertTrue(press(press, true))
                assertTrue(press(repeat(press), false))
                assertTrue(router.consumeMultiple(batch(press), false))
                assertEquals(1, actions.size)
                assertEquals(Release.CONSUME, up(press))
                assertTrue(press(press, false))
                assertTrue(press(repeat(press), false))
                assertEquals(if (action == android.view.inputmethod.EditorInfo.IME_ACTION_NONE) 3 else 2, actions.size)
                assertTrue(press(repeat(press), true))
                assertTrue(press(repeat(press), false))
                assertEquals(if (action == android.view.inputmethod.EditorInfo.IME_ACTION_NONE) 3 else 2, actions.size)
                assertEquals(Release.CONSUME, up(press))
            }
        }
    }

    private val actions = mutableListOf<KeyboardAction>()
    private val router = HardwareKeyRouter { actions.add(it) }

    @Test fun losingWindowFocusRetiresHeldKeysEvenAfterFocusReturns() = checkInterruption { panel ->
        panel.dispatchWindowFocusChanged(false)
        panel.dispatchWindowFocusChanged(true)
    }

    @Test fun cancellingPendingInputRetiresHeldKeys() = checkInterruption { it.cancelPendingInputEvents() }

    @Test fun detachingTheInputViewRetiresHeldKeys() = checkInterruption { panel ->
        val activity = panel.context as Activity
        activity.setContentView(View(activity))
        assertFalse(panel.isAttachedToWindow)
    }

    private fun checkInterruption(interrupt: (ZeroInputView) -> Unit) {
        val owner = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = owner.get().apply { setTheme(R.style.Theme_ZeroInput) }
            val panel = ZeroInputView(activity)
            activity.setContentView(panel)
            panel.onCancelHardwareKeys = router::cancel
            val delete = key()
            val back = key(KeyEvent.KEYCODE_BACK)
            assertTrue(down(delete))
            assertTrue(down(back, panel = true))
            panel.dispatchWindowFocusChanged(true)
            assertTrue(down(repeat(delete)))
            assertEquals(2, actions.size)
            interrupt(panel)
            assertTrue(down(repeat(delete)))
            assertEquals(2, actions.size)
            assertTrue(router.consumeMultiple(batch(delete), isolated = false))
            assertEquals(Release.CONSUME, up(back, KeyEvent.FLAG_TRACKING))
            assertEquals(Release.CONSUME, up(delete))
            val fresh = key(start = 200)
            assertTrue(down(fresh))
            assertTrue(down(repeat(fresh)))
            assertEquals(4, actions.size)
            assertEquals(Release.CONSUME, up(fresh))
            panel.release()
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun draftBatchesNeitherDispatchNorReplaceAnActivePress() {
        val press = key()
        assertTrue(down(press, isolated = true))
        for (code in listOf(KeyEvent.KEYCODE_UNKNOWN, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_SPACE,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_PASTE, KeyEvent.KEYCODE_TAB)) {
            assertTrue(router.consumeMultiple(batch(key(code)), isolated = true))
        }
        assertFalse(router.consumeMultiple(batch(key(KeyEvent.KEYCODE_VOLUME_DOWN)), isolated = true))
        assertEquals(listOf(KeyboardAction.Backspace), actions)
        assertTrue(down(repeat(press), isolated = true))
        assertEquals(2, actions.size)
        assertEquals(Release.CONSUME, up(press))
    }

    @Test fun retiredBatchesRequireTheOriginalDeviceKeyAndDownTime() {
        val press = key()
        down(press, isolated = true)
        router.cancel()
        for (other in listOf(key(device = 2), key(start = 2), key(KeyEvent.KEYCODE_ENTER), key(KeyEvent.KEYCODE_UNKNOWN))) {
            assertFalse(router.consumeMultiple(batch(other), isolated = false))
        }
        assertTrue(router.consumeMultiple(batch(press), isolated = false))
        assertEquals(Release.CONSUME, up(press))
        assertFalse(router.consumeMultiple(batch(press), isolated = false))
        assertEquals(1, actions.size)
    }

    @Test fun batchAcrossTargetsRetiresTheHoldEvenIfTheOriginalTargetReturns() {
        for (isolated in listOf(true, false)) {
            val press = key()
            down(press, isolated = isolated)
            assertTrue(router.consumeMultiple(batch(press), isolated = !isolated))
            assertTrue(down(repeat(press), isolated = isolated))
            assertEquals(Release.CONSUME, up(press))
        }
        assertEquals(2, actions.size)
    }

    @Test fun onlyTheOriginalPressCanRepeatUntilItsRelease() {
        val press = key()
        assertTrue(down(press))
        assertTrue(down(repeat(press)))
        assertTrue(down(repeat(key(start = 2))))
        assertEquals(Release.DELEGATE, up(key(start = 2)))
        assertEquals(Release.CONSUME, up(press))
        assertTrue(down(repeat(press)))
        assertEquals(listOf(KeyboardAction.Backspace, KeyboardAction.Backspace), actions)
        assertEquals(Release.DELEGATE, up(press))
    }

    @Test fun cancelledKeysIgnoreRepeatsAndConsumeTheirOwnReleasesAcrossDevices() {
        val a = key()
        val b = key(device = 2)
        down(a)
        router.cancel()
        down(b)
        down(repeat(a))
        down(repeat(b))
        assertEquals(3, actions.size)
        assertEquals(Release.CONSUME, up(a))
        assertEquals(Release.CONSUME, up(b))
    }

    @Test fun delayedReleaseFromALostPressCannotEndANewPressOfTheSameKey() {
        val old = key()
        val fresh = key(start = 3)
        down(old)
        router.cancel()
        down(fresh)
        assertEquals(Release.DELEGATE, up(old))
        assertTrue(down(repeat(fresh)))
        assertEquals(3, actions.size)
        assertEquals(Release.CONSUME, up(fresh))
    }

    @Test fun reentrantCancellationDuringDispatchRetiresTheOriginalDown() {
        var deliveries = 0
        lateinit var target: HardwareKeyRouter
        target = HardwareKeyRouter { deliveries++; target.cancel() }
        assertTrue(target.down(key(), true, true, false))
        assertTrue(target.down(repeat(key()), true, true, false))
        assertEquals(1, deliveries)
    }

    @Test fun crossingTheDraftBoundaryEndsRepeatInBothDirections() {
        for (isolated in listOf(false, true)) {
            assertTrue(down(key(), isolated = isolated))
            assertTrue(down(repeat(key()), isolated = !isolated))
            assertTrue(down(repeat(key()), isolated = isolated))
            assertEquals(Release.CONSUME, up(key()))
        }
        assertEquals(2, actions.size)
    }

    @Test fun lostBindingRetiresAHoldEvenIfTheConnectionReturns() {
        val press = key()
        down(press)
        assertTrue(down(repeat(press), bound = false))
        assertTrue(down(repeat(press)))
        assertEquals(1, actions.size)
        assertEquals(Release.CONSUME, up(press))
        assertFalse(down(key(), bound = false))
        assertTrue(down(key(), bound = false, isolated = true))
        assertTrue(down(repeat(press)))
        assertEquals(1, actions.size)
    }

    @Test fun shortcutsPassThroughOnlyOutsideIsolatedEditors() {
        for (modifier in listOf(KeyEvent.META_CTRL_ON, KeyEvent.META_ALT_ON, KeyEvent.META_META_ON)) {
            val shortcut = key(meta = modifier)
            assertFalse(down(shortcut))
            assertEquals(Release.DELEGATE, up(shortcut))
            assertTrue(down(shortcut, isolated = true))
            assertTrue(down(repeat(key())))
            assertEquals(Release.CONSUME, up(shortcut))
        }
        for (code in listOf(KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_FORWARD_DEL)) {
            assertFalse(down(key(code)))
            assertTrue(down(key(code), isolated = true))
            assertEquals(Release.CONSUME, up(key(code)))
        }
        assertFalse(down(key(KeyEvent.KEYCODE_VOLUME_UP), isolated = true))
        assertTrue(actions.isEmpty())
    }

    @Test fun keypadEnterFollowsEnterPolicyAndCannotRepeatIntoAnotherEditor() {
        val enter = key(KeyEvent.KEYCODE_NUMPAD_ENTER)
        assertTrue(down(enter, isolated = true))
        assertEquals(listOf(KeyboardAction.Enter), actions)
        router.cancel()
        assertTrue(down(repeat(enter)))
        assertEquals(Release.CONSUME, up(enter))
        assertEquals(1, actions.size)
        assertTrue(down(enter))
        assertEquals(Release.CONSUME, up(enter))
        assertEquals(listOf(KeyboardAction.Enter, KeyboardAction.Enter), actions)
        assertFalse(down(enter, bound = false))
        assertTrue(down(enter, bound = false, isolated = true))
        assertEquals(Release.CONSUME, up(enter))
        assertEquals(2, actions.size)
    }

    @Test fun editingShortcutsStayInTheDraftWithoutTriggeringActionsOrLeakingRepeats() {
        val shortcuts = listOf(
            key(KeyEvent.KEYCODE_CUT), key(KeyEvent.KEYCODE_COPY), key(KeyEvent.KEYCODE_PASTE),
            key(KeyEvent.KEYCODE_CLEAR), key(KeyEvent.KEYCODE_INSERT, meta = KeyEvent.META_SHIFT_ON),
            key(KeyEvent.KEYCODE_INSERT, meta = KeyEvent.META_CTRL_ON),
            key(KeyEvent.KEYCODE_NUMPAD_ENTER, meta = KeyEvent.META_CTRL_ON),
        )
        for (shortcut in shortcuts) {
            assertFalse(down(shortcut))
            assertEquals(Release.DELEGATE, up(shortcut))
            for (bound in listOf(true, false)) {
                assertTrue(down(shortcut, bound = bound, isolated = true))
                router.cancel()
                assertTrue(down(repeat(shortcut)))
                assertEquals(Release.CONSUME, up(shortcut))
            }
        }
        assertTrue(actions.isEmpty())
    }

    @Test fun backRequiresActiveTrackedUncancelledReleaseInTheOriginalPanel() {
        val back = key(KeyEvent.KEYCODE_BACK)
        assertFalse(down(back))
        assertEquals(Release.DELEGATE, up(back, KeyEvent.FLAG_TRACKING))
        assertTrue(down(back, panel = true))
        assertEquals(Release.CONSUME, up(back))
        assertTrue(down(back, panel = true))
        assertEquals(Release.CONSUME, up(back, KeyEvent.FLAG_TRACKING or KeyEvent.FLAG_CANCELED))
        assertTrue(down(back, panel = true))
        router.cancel()
        assertTrue(down(repeat(back), panel = true))
        assertEquals(Release.CONSUME, up(back, KeyEvent.FLAG_TRACKING))
        assertTrue(down(back, panel = true))
        assertEquals(Release.BACK, up(back, KeyEvent.FLAG_TRACKING))
        assertTrue(actions.isEmpty())
    }

    @Test fun spaceAndEnterRemainIndependentWhenBothAreHeld() {
        val space = key(KeyEvent.KEYCODE_SPACE)
        val enter = key(KeyEvent.KEYCODE_ENTER)
        down(space)
        down(enter)
        assertEquals(Release.CONSUME, up(enter))
        down(repeat(space))
        assertEquals(listOf(KeyboardAction.Space, KeyboardAction.Enter, KeyboardAction.Space), actions)
        router.clear()
        assertEquals(Release.DELEGATE, up(space))
    }

    @Test fun missingReleasesAreBoundedAndEvictedRepeatsCannotDispatch() {
        for (device in 1..40) down(key(device = device))
        assertEquals(Release.DELEGATE, up(key(device = 1)))
        assertTrue(down(repeat(key(device = 2))))
        assertTrue(down(repeat(key(device = 40))))
        assertEquals(41, actions.size)
    }

    private fun key(code: Int = KeyEvent.KEYCODE_DEL, start: Long = 1, device: Int = 1, meta: Int = 0) =
        KeyEvent(start, start, KeyEvent.ACTION_DOWN, code, 0, meta, device, 0)
    private fun repeat(event: KeyEvent) = KeyEvent.changeTimeRepeat(event, event.downTime + 100, 1)
    @Suppress("DEPRECATION")
    private fun batch(event: KeyEvent) = KeyEvent.changeAction(repeat(event), KeyEvent.ACTION_MULTIPLE)
    private fun down(event: KeyEvent, bound: Boolean = true, isolated: Boolean = false, panel: Boolean = false) =
        router.down(event, bound, isolated, panel)
    private fun up(event: KeyEvent, flags: Int = 0) =
        router.up(KeyEvent.changeFlags(KeyEvent.changeAction(event, KeyEvent.ACTION_UP), flags))
}
