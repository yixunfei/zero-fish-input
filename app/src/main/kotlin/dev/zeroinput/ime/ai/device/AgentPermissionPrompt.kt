package dev.zeroinput.ime.ai.device

import android.content.Context
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import dev.zeroinput.ime.R

internal fun confirmAgentPermission(
    context: Context, title: String, message: String,
    eligible: () -> Boolean, granted: () -> Boolean, alreadyGranted: () -> Unit, request: () -> Unit,
): AlertDialog? {
    if (!eligible()) return null
    if (granted()) {
        alreadyGranted()
        return null
    }
    return AlertDialog.Builder(context).setTitle(title).setMessage(message)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.agent_request_android_permission) { _, _ ->
            if (eligible()) {
                if (granted()) alreadyGranted() else request()
            }
        }.create().also {
            it.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            it.show()
        }
}
