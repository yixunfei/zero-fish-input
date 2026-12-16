package dev.zeroinput.ime.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.util.TypedValue
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.TooltipCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors

// Only the target of a split pointer-up sees UP. Siblings can receive MOVE with the same flag.
internal class PanelButton : MaterialButton {
    constructor(context: Context) : super(context)
    constructor(context: Context, style: Int) : super(context, null, style)

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        if (event.isCancelledRelease) event.dispatchAsCancel { super.dispatchTouchEvent(it) }
        else super.dispatchTouchEvent(event)

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        // Android removes posted clicks, but a held button can still click on UP.
        isPressed = false
    }
}

internal class PanelImageButton(context: Context) : AppCompatImageButton(context) {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        if (event.isCancelledRelease) event.dispatchAsCancel { super.dispatchTouchEvent(it) }
        else super.dispatchTouchEvent(event)

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        isPressed = false
    }
}

internal fun panelIconButton(context: Context, icon: Int, description: Int, action: () -> Unit) =
    PanelImageButton(context).apply {
        setImageResource(icon)
        contentDescription = context.getString(description)
        TooltipCompat.setTooltipText(this, contentDescription)
        val backgroundValue = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, backgroundValue, true)
        setBackgroundResource(backgroundValue.resourceId)
        imageTintList = ColorStateList.valueOf(MaterialColors.getColor(context,
            com.google.android.material.R.attr.colorOnSurface, Color.BLACK))
        val padding = (14 * resources.displayMetrics.density).toInt()
        setPadding(padding, padding, padding, padding)
        setOnClickListener { action() }
    }
