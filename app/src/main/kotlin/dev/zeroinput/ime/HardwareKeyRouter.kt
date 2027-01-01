package dev.zeroinput.ime

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import dev.zeroinput.ime.core.EditorInputOptions
import dev.zeroinput.ime.core.EnterAction
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.ZeroInputView

internal fun allowsRepeatedNewline(info: EditorInfo?, composing: Boolean): Boolean =
    !composing && info != null && info.inputType and android.text.InputType.TYPE_MASK_CLASS == android.text.InputType.TYPE_CLASS_TEXT &&
        info.inputType and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0 &&
        EditorInputOptions.enterAction(info) == EnterAction.NEW_LINE

internal val ZeroInputView?.hasIsolatedHardwareTarget: Boolean
    get() = this != null && (isPrivateDraftOpen || isTextStegoOpen || isShapeLookupOpen || isSearchEditing ||
        isAiOpen || hasHandwritingStrokes)

/** Main-thread ownership of physical key sequences. Never retain events, text, views or connections. */
internal class HardwareKeyRouter(private val dispatch: (KeyboardAction) -> Unit) {
    enum class Release { DELEGATE, CONSUME, BACK }

    private class Press(event: KeyEvent, val isolated: Boolean, var active: Boolean) {
        val device = event.deviceId
        val code = event.keyCode
        val start = event.downTime

        fun matches(event: KeyEvent) = code == event.keyCode && device == event.deviceId && start == event.downTime

        fun retiredFor(targetIsolated: Boolean): Boolean {
            if (isolated != targetIsolated) active = false
            return !active
        }
    }

    private val held = ArrayList<Press>(MAX_HELD)

    /** Keep consuming the rest of the physical press even after the target disappears. */
    fun cancel() {
        for (index in held.indices) held[index].active = false
    }

    fun clear() = held.clear()

    /** Android may turn an unhandled batch into a fresh down/up pair, even for a retired press. */
    fun consumeMultiple(event: KeyEvent, isolated: Boolean): Boolean {
        val previous = held.firstOrNull { it.matches(event) }
        if (previous?.retiredFor(isolated) == true) return true
        // UNKNOWN carries a character sequence. Do not read or replay its payload.
        return isolated && (event.keyCode == KeyEvent.KEYCODE_UNKNOWN || isEditingKey(event))
    }

    fun down(event: KeyEvent, bound: Boolean, isolated: Boolean, canNavigateBack: Boolean,
        repeatedNewline: Boolean = false): Boolean {
        val repeat = event.repeatCount > 0
        val previous = if (repeat) held.firstOrNull { it.matches(event) } else {
            // A new down replaces a lost release from this device, including a shortcut.
            held.removeAll { it.device == event.deviceId && it.code == event.keyCode }
            null
        }
        if (previous?.retiredFor(isolated) == true) return true
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (repeat) return previous != null
            if (!canNavigateBack) return false
            remember(event, isolated, active = true)
            event.startTracking()
            return true
        }

        val plain = !event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed
        val action = if (bound && plain) actionFor(event) else null
        if (previous != null && action == null) {
            previous.active = false
            return true
        }
        if (action == null) {
            if (!isolated || !isEditingKey(event)) return false
            if (!repeat) remember(event, isolated, active = false)
            return true
        }
        // A repeat alone cannot establish ownership in a new IME session.
        if (repeat && previous == null) return true
        // Never reinterpret a held confirmation as a host action after the preedit disappears.
        val repeatable = action != KeyboardAction.Enter || (!isolated && repeatedNewline)
        if (!repeat) remember(event, isolated, active = repeatable)
        else if (!repeatable) {
            previous?.active = false
            return true
        }
        // Dispatch can synchronously switch panels and retire this very press.
        dispatch(action)
        return true
    }

    fun up(event: KeyEvent): Release {
        val index = held.indexOfFirst { it.matches(event) }
        if (index < 0) return Release.DELEGATE
        val press = held.removeAt(index)
        return if (press.active && press.code == KeyEvent.KEYCODE_BACK && event.isTracking && !event.isCanceled) {
            Release.BACK
        } else Release.CONSUME
    }

    private fun remember(event: KeyEvent, isolated: Boolean, active: Boolean) {
        if (held.size == MAX_HELD) held.removeAt(0)
        held.add(Press(event, isolated, active))
    }

    private fun isEditingKey(event: KeyEvent) = when (event.keyCode) {
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.KEYCODE_CLEAR,
        KeyEvent.KEYCODE_CUT, KeyEvent.KEYCODE_COPY, KeyEvent.KEYCODE_PASTE, KeyEvent.KEYCODE_INSERT,
        KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_SPACE -> true
        else -> event.isPrintingKey
    }

    private fun actionFor(event: KeyEvent): KeyboardAction? = when (event.keyCode) {
        KeyEvent.KEYCODE_DEL -> KeyboardAction.Backspace
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> KeyboardAction.Enter
        KeyEvent.KEYCODE_SPACE -> KeyboardAction.Space
        else -> event.unicodeChar.takeIf {
            Character.isValidCodePoint(it) && it !in 0xD800..0xDFFF && !Character.isISOControl(it)
        }?.let {
            val value = String(Character.toChars(it))
            if (value.length == 1 && value[0].isLetter()) KeyboardAction.Text(value, capsLock = event.isCapsLockOn)
            else KeyboardAction.LiteralText(value, mayExtendPinyin = value == "'" || value == ";")
        }
    }

    private companion object {
        const val MAX_HELD = 16
    }
}
