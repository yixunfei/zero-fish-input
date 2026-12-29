package dev.zeroinput.ime.ai

import android.content.Context
import android.os.Build
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.annotation.StringRes
import androidx.core.widget.doAfterTextChanged
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ui.limitAiDraft

internal enum class NativeAssistantReadiness(@StringRes val message: Int) {
    LOADING(R.string.ai_assistant_configuration_loading),
    FAILED(R.string.ai_assistant_configuration_failed),
    DISABLED(R.string.ai_assistant_disabled),
    OFFLINE(R.string.ai_assistant_network_disabled),
    UNCONFIGURED(R.string.ai_assistant_configuration_required),
    READY(R.string.ai_native_notice),
}

internal class AiNativePromptView(context: Context) : LinearLayout(context) {
    var onSend: (String) -> Unit = {}
    var onStop: () -> Unit = {}
    var onFull: () -> Unit = {}
    var onSettings: () -> Unit = {}
    private var availability = NativeAssistantReadiness.LOADING
    private var busy = false
    private val status = TextView(context).apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        setText(availability.message)
    }
    private val answer = TextView(context).apply { setTextIsSelectable(true) }
    private val prompt = EditText(context).apply {
        id = R.id.ai_native_prompt; setHint(R.string.ai_native_question); maxLines = 3
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        limitAiDraft(8_192)
        isSaveEnabled = false
    }
    private val send = Button(context).apply {
        setText(R.string.ai_native_send)
        setOnClickListener { if (canSend()) onSend(prompt.text.toString().trim()) }
    }
    private val stopOrSettings = Button(context).apply {
        setOnClickListener {
            if (busy) onStop() else if (needsSettings()) onSettings()
        }
    }
    init {
        orientation = VERTICAL; isSaveEnabled = false; importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        val padding = (12 * resources.displayMetrics.density).toInt(); setPadding(padding, padding, padding, padding)
        addView(status)
        addView(ScrollView(context).apply { addView(answer) }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(prompt)
        addView(LinearLayout(context).apply {
            listOf(send, stopOrSettings, Button(context).apply { setText(R.string.ai_native_full); setOnClickListener { onFull() } }).forEach {
                it.maxLines = 2; addView(it, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
        })
        prompt.doAfterTextChanged {
            send.isEnabled = canSend()
            if (!busy && availability == NativeAssistantReadiness.READY && !send.isEnabled) {
                status.setText(R.string.ai_native_notice)
            }
        }
        refreshActions()
    }
    private fun canSend() = !busy && availability == NativeAssistantReadiness.READY && prompt.text.isNotBlank()
    private fun needsSettings() = availability != NativeAssistantReadiness.READY && availability != NativeAssistantReadiness.LOADING
    private fun refreshActions() {
        send.isEnabled = canSend()
        prompt.isEnabled = !busy
        stopOrSettings.isEnabled = busy || needsSettings()
        stopOrSettings.setText(if (busy || !needsSettings()) R.string.ai_run_stop else dev.zeroinput.ime.ui.R.string.ai_chat_open_settings)
    }
    fun readiness(value: NativeAssistantReadiness) {
        availability = value
        status.setText(value.message)
        refreshActions()
    }
    fun running(value: Boolean) { busy = value; refreshActions() }
    fun result(text: String) { answer.text = text }
    fun status(label: Int) { status.setText(label) }
    fun clear() {
        busy = false
        prompt.text.clear()
        prompt.error = null
        answer.text = ""
        readiness(NativeAssistantReadiness.LOADING)
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(heightMeasureSpec).takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val height = minOf(available, (360 * resources.displayMetrics.density).toInt())
        prompt.maxLines = if (height < 300 * resources.displayMetrics.density) 1 else 3
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    }
}
