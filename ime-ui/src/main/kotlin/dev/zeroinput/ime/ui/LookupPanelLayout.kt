package dev.zeroinput.ime.ui

import android.view.View
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams

/** In a single-row panel the results share the query's height. Return the grid's actual width. */
internal fun LinearLayout.arrangeLookup(
    widthPx: Int,
    inline: Boolean,
    controls: View,
    results: View,
    detail: View? = null,
): Int {
    val controlsWidth = if (inline) minOf(widthPx / 2, (160 * resources.displayMetrics.density).toInt())
        else LayoutParams.MATCH_PARENT
    if (controls.layoutParams.width != controlsWidth) {
        isBaselineAligned = false
        orientation = if (inline) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val controlsHeight = if (inline) LayoutParams.MATCH_PARENT else (48 * resources.displayMetrics.density).toInt()
        controls.layoutParams = LayoutParams(controlsWidth, controlsHeight)
        fun resultParams() = if (inline) LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            else LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        results.layoutParams = resultParams()
        detail?.layoutParams = resultParams()
    }
    return if (inline) widthPx - controlsWidth else widthPx
}
