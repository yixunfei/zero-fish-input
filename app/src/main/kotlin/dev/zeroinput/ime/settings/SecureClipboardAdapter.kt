package dev.zeroinput.ime.settings

import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageButton
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import dev.zeroinput.ime.R
import dev.zeroinput.ime.management.bindRowAction
import dev.zeroinput.userdata.SecureClipboardMetadata
import java.text.DateFormat
import java.util.Date

internal fun SecureClipboardMetadata.rowTitle(context: android.content.Context, position: Int): String =
    label.ifBlank { context.getString(R.string.secure_clipboard_ordinal, position + 1) }

internal fun SecureClipboardMetadata.rowDetails(context: android.content.Context): String {
    val locale = context.resources.configuration.locales[0]
    val updatedAt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale)
        .format(Date(updatedAtEpochMillis))
    return valueLength?.let { context.getString(R.string.secure_item_details, it, updatedAt) }
        ?: context.getString(R.string.secure_item_unavailable, updatedAt)
}

internal class SecureClipboardAdapter(
    private val onDelete: (SecureClipboardMetadata) -> Unit,
) : ListAdapter<SecureClipboardMetadata, SecureClipboardAdapter.Holder>(Difference) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val density = parent.resources.displayMetrics.density
        val row = LinearLayout(parent.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((20 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
            minimumHeight = (72 * density).toInt()
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val texts = LinearLayout(parent.context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val label = TextView(parent.context).apply {
            textSize = 17f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val details = TextView(parent.context).apply {
            textSize = 12f
            alpha = 0.68f
            maxLines = 3
        }
        texts.addView(label)
        texts.addView(details)
        val delete = AppCompatImageButton(parent.context).apply {
            setImageResource(R.drawable.ic_delete)
            setBackgroundResource(selectableBorderlessBackground(context))
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
            filterTouchesWhenObscured = true
        }
        row.addView(texts)
        row.addView(delete)
        return Holder(row, label, details, delete)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = getItem(position)
        val context = holder.itemView.context
        holder.label.text = item.rowTitle(context, position)
        holder.details.text = item.rowDetails(context)
        holder.delete.contentDescription = if (item.label.isBlank()) {
            context.getString(R.string.secure_item_delete_description, holder.label.text, holder.details.text)
        } else context.getString(R.string.delete_secure_item)
        holder.delete.bindRowAction { onDelete(item) }
    }

    override fun onViewRecycled(holder: Holder) {
        holder.clearMetadata()
    }

    private fun selectableBorderlessBackground(context: android.content.Context): Int {
        val values = context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless))
        return values.getResourceId(0, 0).also { values.recycle() }
    }

    class Holder(
        itemView: LinearLayout,
        val label: TextView,
        val details: TextView,
        val delete: AppCompatImageButton,
    ) : RecyclerView.ViewHolder(itemView) {
        fun clearMetadata() {
            label.text = ""
            details.text = ""
            delete.contentDescription = null
            delete.bindRowAction(null)
        }
    }

    private object Difference : DiffUtil.ItemCallback<SecureClipboardMetadata>() {
        override fun areItemsTheSame(oldItem: SecureClipboardMetadata, newItem: SecureClipboardMetadata): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: SecureClipboardMetadata, newItem: SecureClipboardMetadata): Boolean =
            oldItem == newItem
    }
}
