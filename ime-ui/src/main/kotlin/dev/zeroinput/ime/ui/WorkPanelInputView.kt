package dev.zeroinput.ime.ui

import android.content.Context
import android.os.Build
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors

/** A bounded draft viewport and a candidate row in the same column as the keyboard. */
internal class WorkPanelInputView(context: Context) : LinearLayout(context) {
    val draft = FrameLayout(context)
    val candidates = FrameLayout(context)
    val dividerHeight = resources.displayMetrics.density.toInt().coerceAtLeast(1)

    init {
        orientation = VERTICAL
        isSaveEnabled = false
        isSaveFromParentEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        val surface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface)
        val variant = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurfaceVariant, surface)
        val outline = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutline)
        setBackgroundColor(ColorUtils.blendARGB(surface, variant, 0.65f))
        val inset = (4 * resources.displayMetrics.density).toInt()
        setPadding(inset, 0, inset, 0)
        addView(View(context).apply {
            setBackgroundColor(outline)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(LayoutParams.MATCH_PARENT, dividerHeight))
        addView(draft, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        // Without candidates the draft can use the entire height. Key rows stay in place.
        addView(candidates, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
}
