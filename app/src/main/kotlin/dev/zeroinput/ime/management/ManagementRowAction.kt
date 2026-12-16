package dev.zeroinput.ime.management

import android.view.View

/** Android resolves a posted click against the listener installed when it runs. */
internal fun View.bindRowAction(listener: View.OnClickListener?) {
    cancelPendingInputEvents()
    isPressed = false
    setOnClickListener(listener)
}
