package dev.zeroinput.ime.settings

import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.text.TextUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.appcompat.widget.AppCompatImageButton
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.R
import dev.zeroinput.ime.management.bindRowAction
import dev.zeroinput.userdata.UserTerm

class UserDictionaryAdapter(
    private val onEdit: (UserTerm) -> Unit = {},
    private val onDelete: (UserTerm) -> Unit,
) : ListAdapter<UserTerm, UserDictionaryAdapter.Holder>(Difference) {
    private var revision = 0L
    private var displayedRevision = 0L
    private val bound = mutableSetOf<Holder>()

    fun submit(values: List<UserTerm>) {
        val expected = ++revision
        bound.forEach { clear(it) }
        // ListAdapter clears synchronously for null. An empty list would first schedule a diff.
        submitList(if (values.isEmpty()) null else values.toList()) {
            if (revision != expected) return@submitList
            displayedRevision = expected
            if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val density = parent.resources.displayMetrics.density
        val row = LinearLayout(parent.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((16 * density).toInt(), (8 * density).toInt(), (4 * density).toInt(), (8 * density).toInt())
            minimumHeight = (64 * density).toInt()
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val textGroup = LinearLayout(parent.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            minimumHeight = (48 * density).toInt()
            isFocusable = true
            filterTouchesWhenObscured = true
        }
        val value = TextView(parent.context).apply {
            textSize = 17f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val details = TextView(parent.context).apply {
            textSize = 12f
            alpha = 0.64f
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }
        textGroup.addView(value)
        textGroup.addView(details)
        val remove = AppCompatImageButton(parent.context).apply {
            setImageResource(R.drawable.ic_delete)
            contentDescription = context.getString(R.string.user_dictionary_delete)
            val attributes = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless))
            try {
                setBackgroundResource(attributes.getResourceId(0, 0))
            } finally {
                attributes.recycle()
            }
            filterTouchesWhenObscured = true
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
        }
        row.addView(textGroup)
        row.addView(remove)
        return Holder(row, textGroup, value, details, remove)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        bound += holder
        // Until the new diff commits, getItem still points at the retired page.
        if (displayedRevision != revision) return clear(holder)
        val term = getItem(position)
        val expected = revision
        holder.texts.bindRowAction { if (revision == expected) onEdit(term) }
        holder.value.text = term.value
        val language = holder.itemView.context.getString(
            when (term.language) {
                InputLanguage.CHINESE -> R.string.language_chinese
                InputLanguage.ENGLISH -> R.string.language_english
            },
        )
        holder.details.text = holder.itemView.context.getString(
            R.string.user_dictionary_item_details,
            term.shortcut,
            language,
            term.frequency,
        )
        holder.remove.bindRowAction { if (revision == expected) onDelete(term) }
        holder.remove.contentDescription = holder.itemView.context.getString(R.string.user_dictionary_delete_named, term.value)
    }

    override fun onViewRecycled(holder: Holder) {
        bound -= holder
        clear(holder)
        super.onViewRecycled(holder)
    }

    private fun clear(holder: Holder) {
        holder.value.text = ""
        holder.details.text = ""
        holder.remove.bindRowAction(null)
        holder.texts.bindRowAction(null)
        holder.remove.contentDescription = null
    }

    class Holder(
        itemView: LinearLayout,
        val texts: LinearLayout,
        val value: TextView,
        val details: TextView,
        val remove: AppCompatImageButton,
    ) : RecyclerView.ViewHolder(itemView)

    private object Difference : DiffUtil.ItemCallback<UserTerm>() {
        override fun areItemsTheSame(oldItem: UserTerm, newItem: UserTerm): Boolean = oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: UserTerm, newItem: UserTerm): Boolean = oldItem == newItem
    }
}
