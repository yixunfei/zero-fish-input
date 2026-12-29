package dev.zeroinput.ime.ai.device

import android.content.Context
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.zeroinput.ime.R

internal class DeviceTaskOverlay(
    context: Context,
    title: String,
    detail: String,
    approvalRequired: Boolean,
) : LinearLayout(context) {
    constructor(context: Context) : this(context, context.getString(R.string.ai_device_agent_running), "", false)

    var onDecision: ((Boolean) -> Unit)? = null

    init {
        orientation = VERTICAL
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        setPadding(dp(16), dp(12), dp(16), dp(12))
        setBackgroundColor(0xEE202124.toInt())
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(dp(16) + bars.left, dp(12) + bars.top, dp(16) + bars.right, dp(12) + bars.bottom)
            insets
        }
        addView(TextView(context).apply {
            text = title
            setTextColor(0xffffffff.toInt())
            textSize = 16f
        })
        // Only the detail may shrink. The parent measures the actual title and controls at the current font scale.
        val scroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val spec = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) {
                    MeasureSpec.makeMeasureSpec(minOf(dp(160), MeasureSpec.getSize(heightMeasureSpec)), MeasureSpec.AT_MOST)
                } else heightMeasureSpec
                super.onMeasure(widthMeasureSpec, spec)
            }
        }
        scroll.addView(TextView(context).apply {
            text = detail
            setTextColor(0xffe8eaed.toInt())
            textSize = 14f
            isSaveEnabled = false
        })
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, 1f))
        if (approvalRequired) {
            val row = LinearLayout(context)
            row.addView(button(R.string.ai_device_agent_decline, false), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            row.addView(button(R.string.ai_device_agent_approve, true), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(row)
        } else addView(button(R.string.ai_device_agent_stop, false))
    }

    private fun button(label: Int, accepted: Boolean) = Button(context).apply {
        setText(label)
        setAllCaps(false)
        setSingleLine(false)
        minHeight = dp(48)
        setOnClickListener { onDecision?.invoke(accepted) }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
