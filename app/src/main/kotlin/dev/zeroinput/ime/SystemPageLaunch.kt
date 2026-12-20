package dev.zeroinput.ime

import android.content.ActivityNotFoundException
import android.content.Context
import android.widget.Toast

/** Synchronous launch failures have no result callback to retire the pending request. */
internal inline fun Context.launchSystemPage(
    onFailure: () -> Unit = {},
    showError: () -> Unit = { Toast.makeText(this, R.string.system_page_unavailable, Toast.LENGTH_LONG).show() },
    launch: () -> Unit,
) {
    try {
        launch()
        return
    } catch (_: ActivityNotFoundException) {
        // The system component may be missing.
    } catch (_: SecurityException) {
        // Device policy may deny the same action.
    }
    onFailure()
    showError()
}
