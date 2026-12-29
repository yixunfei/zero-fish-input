package dev.zeroinput.ime.settings

import android.content.Context
import android.graphics.Rect
import android.view.Gravity
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatImageButton
import androidx.core.view.doOnNextLayout
import androidx.core.view.isEmpty
import com.google.android.material.checkbox.MaterialCheckBox
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ui.ToolbarAction
import dev.zeroinput.ime.ui.ToolbarLayout

/** Keep each control attached to its action when its position changes. */
internal class ToolbarOrderView(context: Context) : LinearLayout(context) {
    private val touchSize = kotlin.math.ceil(48 * resources.displayMetrics.density).toInt()
    private val rows = ToolbarAction.entries.associateWith { Row(it) }
    private lateinit var change: (ToolbarLayout.() -> ToolbarLayout) -> ToolbarLayout

    fun bind(initial: ToolbarLayout, changed: (ToolbarLayout.() -> ToolbarLayout) -> ToolbarLayout) {
        orientation = VERTICAL
        change = changed
        if (isEmpty()) initial.order.forEach { addView(rows.getValue(it)) }
        render(initial)
    }

    private fun render(layout: ToolbarLayout) {
        val reordered = layout.order.indices.any { getChildAt(it) !== rows.getValue(layout.order[it]) }
        layout.order.forEachIndexed { index, action ->
            val row = rows.getValue(action)
            if (reordered) bringChildToFront(row)
            row.toggle.isChecked = action !in layout.hidden
            row.up.available(index > 0)
            row.down.available(index < layout.order.lastIndex)
        }
    }

    private fun AppCompatImageButton.available(enabled: Boolean) {
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.32f
    }

    private inner class Row(private val action: ToolbarAction) : LinearLayout(this@ToolbarOrderView.context) {
        val toggle = MaterialCheckBox(context).apply {
            setText(action.label)
            minHeight = touchSize
            isEnabled = action != ToolbarAction.MORE
            setSingleLine(false)
            ellipsize = null
            setOnClickListener {
                val visible = isChecked
                render(change { copy(hidden = if (visible) hidden - action else hidden + action) })
            }
        }
        val up = arrow(-1, R.string.toolbar_move_up)
        val down = arrow(1, R.string.toolbar_move_down)

        init {
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            addView(toggle, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(up, LayoutParams(touchSize, touchSize))
            addView(down, LayoutParams(touchSize, touchSize))
        }

        private fun arrow(step: Int, label: Int) =
            AppCompatImageButton(context, null, android.R.attr.actionButtonStyle).apply {
                setImageResource(R.drawable.ic_arrow_back)
                rotation = if (step < 0) 90f else -90f
                contentDescription = context.getString(label, context.getString(action.label))
                setOnClickListener { move(step, toEdge = false) }
                setOnLongClickListener { move(step, toEdge = true); true }
            }

        private fun move(step: Int, toEdge: Boolean) {
            // Resolve against the latest saved order, even if another settings page moved this action.
            val updated = change {
                val index = order.indexOf(action)
                val target = when {
                    !toEdge -> index + step
                    step < 0 -> 0
                    else -> order.lastIndex
                }
                if (index !in order.indices || target !in order.indices || target == index) this
                else copy(order = order.toMutableList().apply { removeAt(index); add(target, action) })
            }
            render(updated)
            doOnNextLayout { requestRectangleOnScreen(Rect(0, 0, width, height), true) }
        }
    }
}
