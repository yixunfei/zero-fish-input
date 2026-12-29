package dev.zeroinput.ime.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.util.TypedValue
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.AppCompatTextView
import androidx.appcompat.widget.TooltipCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors

internal class PanelButton : MaterialButton {
    constructor(context: Context) : super(context)
    constructor(context: Context, style: Int) : super(context, null, style)

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        event.dispatchWithCancellation { super.dispatchTouchEvent(it) }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        // Android removes posted clicks, but a held button can still click on UP.
        isPressed = false
    }
}

internal class PanelImageButton(context: Context) : AppCompatImageButton(context) {
    fun setActionLabel(description: Int) {
        contentDescription = context.getString(description)
        TooltipCompat.setTooltipText(this, contentDescription)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        event.dispatchWithCancellation { super.dispatchTouchEvent(it) }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        isPressed = false
    }
}

internal class PanelTextButton(context: Context) : AppCompatTextView(context) {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        event.dispatchWithCancellation { super.dispatchTouchEvent(it) }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        isPressed = false
    }
}

internal fun panelIconButton(context: Context, icon: Int, description: Int, action: () -> Unit) =
    PanelImageButton(context).apply {
        setImageResource(icon)
        setActionLabel(description)
        val backgroundValue = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, backgroundValue, true)
        setBackgroundResource(backgroundValue.resourceId)
        imageTintList = ColorStateList.valueOf(MaterialColors.getColor(context,
            com.google.android.material.R.attr.colorOnSurface, Color.BLACK))
        val padding = (14 * resources.displayMetrics.density).toInt()
        setPadding(padding, padding, padding, padding)
        setOnClickListener { action() }
    }
