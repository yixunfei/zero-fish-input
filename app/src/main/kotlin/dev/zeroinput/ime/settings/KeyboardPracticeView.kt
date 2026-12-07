package dev.zeroinput.ime.settings

import android.content.Context
import android.os.Build
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.SpanWatcher
import android.text.Spannable
import android.text.Spanned
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.view.SoftwareKeyboardControllerCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import dev.zeroinput.ime.R

/** Checks only fixed samples in this temporary, ordinary editor. */
internal class KeyboardPracticeView(context: Context) : LinearLayout(context) {
    var onClose: () -> Unit = {}
    private val input = AppCompatEditText(context).apply {
        id = View.generateViewId()
        setHint(R.string.keyboard_practice_input)
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        filters = arrayOf(InputFilter.LengthFilter(64))
        isSaveEnabled = false
    }
    private val keyboard = SoftwareKeyboardControllerCompat(input)
    private val feedback = TextView(context).apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = GONE
    }
    private val closeButton = MaterialButton(context).apply {
        isAllCaps = false
        setText(R.string.keyboard_practice_skip)
        setOnClickListener { onClose() }
    }
    private val checkSample = Runnable { renderResult() }
    private val focusEditor = Runnable {
        if (isVisible && input.hasFocus()) keyboard.show()
    }

    init {
        orientation = VERTICAL
        isVisible = false
        isSaveEnabled = false
        isSaveFromParentEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        addView(TextView(context).apply { setText(R.string.keyboard_practice_example) })
        addView(input, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(feedback)
        addView(closeButton)
        input.doAfterTextChanged { scheduleCheck() }
        // An editor can finish composing without changing the visible string.
        input.text?.let { text ->
            val composingWatcher = object : SpanWatcher {
                override fun onSpanAdded(text: Spannable, what: Any, start: Int, end: Int) = scheduleCheck()
                override fun onSpanRemoved(text: Spannable, what: Any, start: Int, end: Int) = scheduleCheck()
                override fun onSpanChanged(text: Spannable, what: Any, oldStart: Int, oldEnd: Int, start: Int, end: Int) =
                    scheduleCheck()
            }
            text.setSpan(composingWatcher, 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
    }

    fun open() {
        isVisible = true
        if (input.requestFocus()) input.post(focusEditor)
    }

    fun close() {
        if (!isVisible) return
        isVisible = false
        input.removeCallbacks(focusEditor)
        input.removeCallbacks(checkSample)
        keyboard.hide()
        input.clearFocus()
        input.text?.let { text ->
            BaseInputConnection.removeComposingSpans(text)
            text.clear()
        }
        renderResult()
    }

    private fun scheduleCheck() {
        if (!isVisible) return
        input.removeCallbacks(checkSample)
        input.post(checkSample)
    }

    private fun renderResult() {
        val sample = if (isVisible) input.text?.let(::committedSample) else null
        if (sample != null) feedback.text = context.getString(R.string.keyboard_practice_success, sample)
        else feedback.text = ""
        feedback.isVisible = sample != null
        closeButton.setText(if (sample == null) R.string.keyboard_practice_skip else R.string.keyboard_practice_done)
    }

    private fun committedSample(text: Editable): String? {
        if (BaseInputConnection.getComposingSpanStart(text) >= 0) return null
        return when {
            "你好".contentEquals(text) -> "你好"
            "hello".contentEquals(text) || "hello ".contentEquals(text) -> "hello"
            "Hello".contentEquals(text) || "Hello ".contentEquals(text) -> "hello"
            else -> null
        }
    }
}
