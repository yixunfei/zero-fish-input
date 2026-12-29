package dev.zeroinput.ime.ai

import android.content.Context
import android.graphics.Typeface
import android.text.InputFilter
import android.text.InputType
import android.view.ActionMode
import android.view.DragEvent
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.inputmethod.EditorInfo
import androidx.core.view.children
import androidx.core.widget.addTextChangedListener
import com.google.android.material.textfield.TextInputEditText

internal class LocalWorkbenchField(context: Context) : TextInputEditText(context) {
    var onLimit: () -> Unit = {}

    init {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        typeface = Typeface.MONOSPACE
        minLines = 2
        maxLines = 5
        gravity = Gravity.TOP or Gravity.START
        isSaveEnabled = false
        customSelectionActionModeCallback = SelectionOnly
        customInsertionActionModeCallback = SelectionOnly
    }

    fun limitTo(limit: Int) {
        filters = arrayOf(InputFilter { _, start, end, destination, from, to ->
            if (end - start <= limit - (destination.length - (to - from))) null
            else {
                onLimit()
                destination.subSequence(from, to)
            }
        })
    }

    /** A rejected replacement can still notify watchers with the original selection. */
    fun onContentChange(onEdit: () -> Unit) {
        var replaced: String? = null
        var changed = false
        addTextChangedListener(
            beforeTextChanged = { text, start, count, after ->
                replaced = if (count == after) text?.substring(start, start + count) else null
            },
            onTextChanged = { text, start, _, count ->
                val previous = replaced
                replaced = null
                changed = previous == null || text?.regionMatches(start, previous, 0, count) != true
            },
            afterTextChanged = { if (changed) onEdit() },
        )
    }

    override fun onTextContextMenuItem(id: Int): Boolean =
        id == android.R.id.selectAll && super.onTextContextMenuItem(id)

    override fun onDragEvent(event: DragEvent): Boolean = false

    private object SelectionOnly : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu) = true
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            for (item in menu.children) {
                if (item.itemId != android.R.id.selectAll) item.isVisible = false
            }
            return true
        }
        override fun onActionItemClicked(mode: ActionMode, item: MenuItem) = item.itemId != android.R.id.selectAll
        override fun onDestroyActionMode(mode: ActionMode) = Unit
    }
}
