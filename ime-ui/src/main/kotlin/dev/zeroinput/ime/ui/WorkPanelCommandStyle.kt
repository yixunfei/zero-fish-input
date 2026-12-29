package dev.zeroinput.ime.ui

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.R
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors

/** A single outline for the whole input, including its label and any inline controls. */
internal fun View.workPanelFieldBackground(active: Boolean) = GradientDrawable().apply {
    val density = resources.displayMetrics.density
    val surface = MaterialColors.getColor(this@workPanelFieldBackground, R.attr.colorSurface)
    val primary = MaterialColors.getColor(this@workPanelFieldBackground, R.attr.colorPrimary)
    cornerRadius = 8 * density
    setColor(MaterialColors.layer(surface, primary, if (active) 0.06f else 0.015f))
    setStroke(((if (active) 2 else 1) * density).toInt().coerceAtLeast(1),
        if (active) primary else MaterialColors.getColor(this@workPanelFieldBackground, R.attr.colorOutline))
}

internal fun TextView.styleWorkPanelInput() {
    textSize = 16f
    setTextColor(MaterialColors.getColor(this, R.attr.colorOnSurface))
    setHintTextColor(MaterialColors.layer(MaterialColors.getColor(this, R.attr.colorSurface), currentTextColor, 0.72f))
}

internal fun MaterialButton.styleWorkPanelCommand() {
    val density = resources.displayMetrics.density
    val surface = MaterialColors.getColor(this, R.attr.colorSurface)
    val outline = MaterialColors.getColor(this, R.attr.colorOutline)
    strokeWidth = density.toInt().coerceAtLeast(1)
    strokeColor = ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_selected), intArrayOf()),
        intArrayOf(ColorUtils.blendARGB(surface, outline, 0.4f), MaterialColors.getColor(this, R.attr.colorPrimary), outline),
    )
    cornerRadius = (6 * density).toInt()
    insetTop = (2 * density).toInt()
    insetBottom = (2 * density).toInt()
}
