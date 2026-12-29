package dev.zeroinput.ime.ui

import android.text.InputFilter
import android.widget.EditText
import androidx.core.widget.doAfterTextChanged

fun EditText.limitAiDraft(maxChars: Int) {
    val warning = context.getString(R.string.ai_draft_too_long, maxChars)
    limitEditLength(maxChars, warning) { message ->
        if (message != null || error?.contentEquals(warning) == true) error = message
    }
}

/** Reject the whole edit and preserve any selected text when a replacement cannot fit. */
fun EditText.limitEditLength(
    maxChars: Int,
    warning: CharSequence,
    report: (CharSequence?) -> Unit = { error = it },
) {
    var rejectedReplacement = false
    filters = arrayOf(InputFilter { _, start, end, destination, from, to ->
        val rejected = end - start > maxChars - (destination.length - (to - from))
        rejectedReplacement = rejected && from != to
        // A rejected insertion does not invoke the watcher. A replacement does, and
        // EditText resets its error flag between filtering and notifying the watcher.
        if (!rejectedReplacement) report(if (rejected) warning else null)
        when {
            !rejected -> null
            // setText passes an empty destination even when replacing a nonempty draft.
            destination.isEmpty() -> text.toString()
            else -> destination.subSequence(from, to)
        }
    })
    doAfterTextChanged {
        if (rejectedReplacement) {
            rejectedReplacement = false
            report(warning)
        }
    }
}
