package dev.zeroinput.ime.ui

import android.content.Context
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import com.google.android.material.R as MaterialR

/** Only the space key's physical hold may start capture. */
internal class DictationTouch(val begin: () -> Unit, val end: (Boolean) -> Unit)

/** Occupies the existing toolbar, keeping the held key stationary. */
internal class DictationStatus(context: Context) : LinearLayout(context) {
    var onCancel: () -> Unit = {}
    private var awaitingResult = false
    private val accent = MaterialColors.getColor(this, MaterialR.attr.colorPrimary, 0xff256057.toInt())
    private val ink = MaterialColors.getColor(this, MaterialR.attr.colorOnSurface, 0xff202020.toInt())
    private val progress = ProgressBar(context)
    private val mic = ImageView(context).apply {
        setImageResource(R.drawable.ic_dictation_mic)
        setColorFilter(accent)
    }
    private val label = TextView(context).apply {
        setTextColor(ink)
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 2
        setPadding(dp(10), 0, 0, 0)
        setAutoSizeTextTypeUniformWithConfiguration(10, 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val stop = android.widget.Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        setText(android.R.string.cancel)
        setTextColor(accent)
        gravity = Gravity.CENTER
        minimumWidth = dp(56)
        isFocusable = true
        setOnClickListener { cancelPendingResult() }
    }

    init {
        visibility = GONE
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        setPadding(dp(16), 0, dp(6), 0)
        val surface = MaterialColors.getColor(this, MaterialR.attr.colorSurface, 0xffffffff.toInt())
        setBackgroundColor(ColorUtils.blendARGB(surface, accent, 0.1f))
        addView(progress, dp(22), dp(22))
        addView(mic, dp(22), dp(22))
        addView(label, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(stop, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    // Space owns cancellation until release. The status bar owns it through loading and decoding.
    fun cancelPendingResult() {
        if (!awaitingResult) return
        retireCancelButton()
        onCancel()
    }

    private fun retireCancelButton() {
        awaitingResult = false
        stop.cancelPendingInputEvents()
        stop.isPressed = false
    }

    fun render(seconds: Int?, transcribing: Boolean, preparing: Boolean, loading: Boolean) {
        val pending = transcribing || loading
        if (awaitingResult && !pending) retireCancelButton()
        awaitingResult = pending
        val urgent = seconds != null && seconds >= 25
        val message = when {
            preparing -> context.getString(R.string.dictation_preparing)
            urgent -> context.getString(R.string.dictation_release_now)
            seconds != null -> context.getString(R.string.dictation_elapsed_description, seconds)
            loading -> context.getString(R.string.dictation_loading)
            transcribing -> context.getString(R.string.dictation_processing)
            else -> { visibility = GONE; return }
        }
        // Announce state transitions, not every elapsed second.
        label.accessibilityLiveRegion = if (seconds == null || seconds == 0 || urgent)
            ACCESSIBILITY_LIVE_REGION_POLITE else ACCESSIBILITY_LIVE_REGION_NONE
        if (label.text != message) label.text = message
        mic.isVisible = seconds != null
        progress.isVisible = seconds == null
        stop.isVisible = pending
        visibility = VISIBLE
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
