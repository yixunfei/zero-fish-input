package dev.zeroinput.ime.ui

import android.content.res.ColorStateList
import androidx.core.graphics.ColorUtils
import com.google.android.material.R
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors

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
