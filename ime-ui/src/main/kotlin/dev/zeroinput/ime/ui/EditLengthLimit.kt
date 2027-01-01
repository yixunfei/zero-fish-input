package dev.zeroinput.ime.ui

import android.text.InputFilter
import android.text.Spanned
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
    val limit = EditLengthFilter(this, maxChars, warning, report)
    filters = arrayOf(limit)
    doAfterTextChanged { limit.finishReplacement() }
}

/** A valid edit, including setting the field to a known value, resets this flag. */
fun EditText.hasRejectedEdit(): Boolean = filters.any { it is EditLengthFilter && it.rejected }

private class EditLengthFilter(
    private val field: EditText,
    private val maxChars: Int,
    private val warning: CharSequence,
    private val report: (CharSequence?) -> Unit,
) : InputFilter {
    var rejected = false
        private set
    private var rejectedReplacement = false

    override fun filter(source: CharSequence, start: Int, end: Int, destination: Spanned, from: Int, to: Int): CharSequence? {
        rejected = end - start > maxChars - (destination.length - (to - from))
        rejectedReplacement = rejected && from != to
        // A rejected insertion does not invoke the watcher. A replacement does, and
        // EditText resets its error flag between filtering and notifying the watcher.
        if (!rejectedReplacement) report(if (rejected) warning else null)
        return when {
            !rejected -> null
            // setText passes an empty destination even when replacing a nonempty draft.
            destination.isEmpty() -> field.text.toString()
            else -> destination.subSequence(from, to)
        }
    }

    fun finishReplacement() {
        if (rejectedReplacement) {
            rejectedReplacement = false
            report(warning)
        }
    }
}
