package dev.zeroinput.ime

import android.os.SystemClock
import android.view.inputmethod.InputMethodManager
import dev.zeroinput.ime.testing.InputFixtureActivity

/** Poll on the main thread during fixture startup only, before any editor actions. */
internal fun InputFixtureActivity.initialKeyboardReady(isShown: () -> Boolean): () -> Boolean {
    val manager = getSystemService(InputMethodManager::class.java)
    var requests = 0
    var nextRequest = SystemClock.uptimeMillis() + 1_000
    return ready@{
        if (isFinishing || isDestroyed || !editor.isAttachedToWindow ||
            !editor.hasWindowFocus() || !editor.hasFocus()) return@ready false
        if (isShown()) return@ready manager.isActive(editor)

        // Instrumentation restarts the selected IME's process. Android can lose
        // the first show request before it reconnects the service.
        val now = SystemClock.uptimeMillis()
        if (requests < 3 && now >= nextRequest) {
            requests++
            nextRequest = now + 3_000
            manager.restartInput(editor)
            manager.showSoftInput(editor, 0)
        }
        false
    }
}
