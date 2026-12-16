package dev.zeroinput.ime.ui

import android.view.Gravity
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.withStyledAttributes
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.recyclerview.widget.RecyclerView

internal class EmojiAdapter(
    private val onSelected: (EmojiEntry) -> Unit,
    private val onFavorite: (EmojiEntry, Boolean) -> Unit,
    private val onEdit: (String) -> Unit,
    private val onInteraction: () -> Unit,
) : RecyclerView.Adapter<EmojiAdapter.Holder>() {
    private var values = emptyList<EmojiEntry>()
    private var favorites = emptySet<String>()
    private var allowPersonal = false
    private var searchPending = false
    var showingRecent = false
        private set
    private var revision = 0L
    private var popup: PopupMenu? = null
    private var variantPopup: EmojiVariantPopup? = null
    var interactionRevision = 0L
        private set
    private val bound = mutableSetOf<Holder>()

    // The host can revoke this panel synchronously while refreshing session privacy.
    fun reviewInteraction(): Boolean {
        val request = interactionRevision
        onInteraction()
        return request == interactionRevision
    }

    fun dismissMenus() {
        interactionRevision++
        popup?.dismiss()
        popup = null
        variantPopup?.dismiss()
        variantPopup = null
    }

    /** Keep the old grid in place while retiring its actions before the worker runs. */
    fun beginSearch() {
        if (searchPending) return
        searchPending = true
        dismissMenus()
        bound.forEach {
            it.text.cancelPendingInputEvents()
            it.text.isEnabled = false
        }
    }

    fun submit(entries: List<EmojiEntry>, starred: Set<String>, allowed: Boolean, category: EmojiCategory? = null) {
        // Identical rows can be shared by Recent and Custom without a rebind.
        showingRecent = category == EmojiCategory.RECENT && entries.isNotEmpty()
        val wasPending = searchPending
        searchPending = false
        if (entries == values && favorites == starred && allowPersonal == allowed) {
            // An identical result skips rebinding. Discard touches begun while disabled.
            if (wasPending) bound.forEach {
                it.text.cancelPendingInputEvents()
                it.text.isEnabled = true
            }
            return
        }
        revision++
        dismissMenus()
        bound.forEach(::clearBinding)
        val previousSize = values.size
        values = entries.toList()
        favorites = starred.toSet()
        allowPersonal = allowed
        // Every existing holder must receive the new revision, even for unchanged
        // entries. Explicit ranges retain layout positions without a global reset.
        val shared = minOf(previousSize, values.size)
        if (shared > 0) notifyItemRangeChanged(0, shared)
        if (previousSize > shared) notifyItemRangeRemoved(shared, previousSize - shared)
        if (values.size > shared) notifyItemRangeInserted(shared, values.size - shared)
    }

    fun entry(position: Int): EmojiEntry? = values.getOrNull(position)
    override fun getItemCount(): Int = values.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val density = parent.resources.displayMetrics.density
        val view = ExpressionCellView(parent.context).apply {
            gravity = Gravity.CENTER
            minHeight = (48 * density).toInt()
            setPadding((8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            isClickable = true
            isFocusable = true
            isSaveEnabled = false
            letterSpacing = 0f
            context.withStyledAttributes(attrs = intArrayOf(android.R.attr.selectableItemBackground)) { background = getDrawable(0) }
        }
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        bound += holder
        val entry = values[position]
        val boundRevision = revision
        val view = holder.text
        view.bindExpression(entry)
        view.isEnabled = !searchPending
        view.textSize = if (entry.isWide) 18f else 26f
        view.maxLines = if (entry.isWide) 12 else 1
        view.contentDescription = if (entry.customId != null) "${entry.name} ${entry.value}"
            else entry.displayName(view.resources.configuration.locales[0])
        view.isActivated = entry.value in favorites
        view.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0,
            if (entry.value in favorites) R.drawable.ic_expression_star_small else 0, 0)
        fun current() = !searchPending && boundRevision == revision &&
            values.getOrNull(holder.bindingAdapterPosition) == entry
        view.setOnClickListener { if (current() && reviewInteraction() && current()) onSelected(entry) }
        view.setOnLongClickListener {
            if (current() && (allowPersonal || EmojiCatalog.variants(entry).size > 1)) showMenu(view, entry)
            true
        }
        ViewCompat.replaceAccessibilityAction(view, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
            view.context.getString(R.string.expression_actions)) { _, _ ->
            if (current() && (allowPersonal || EmojiCatalog.variants(entry).size > 1)) {
                showMenu(view, entry); true
            } else false
        }
    }

    override fun onViewRecycled(holder: Holder) {
        bound -= holder
        clearBinding(holder)
        super.onViewRecycled(holder)
    }

    private fun clearBinding(holder: Holder) {
        holder.text.bindExpression(null)
        holder.text.isEnabled = false
        holder.text.isActivated = false
        holder.text.setCompoundDrawablesRelative(null, null, null, null)
        holder.text.contentDescription = null
        holder.text.setOnClickListener(null)
        holder.text.setOnLongClickListener(null)
        ViewCompat.removeAccessibilityAction(holder.text, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK.id)
    }

    private fun showMenu(view: TextView, entry: EmojiEntry) {
        dismissMenus()
        if (!reviewInteraction() || !view.isAttachedToWindow) return
        val request = interactionRevision
        val selected = entry.value in favorites
        popup = PopupMenu(view.context, view).apply {
            if (allowPersonal) {
                menu.add(0, 1, 0, if (selected) R.string.expression_unfavorite else R.string.expression_favorite)
                if (entry.customId != null) menu.add(0, 2, 1, R.string.expression_edit)
            }
            if (EmojiCatalog.variants(entry).size > 1) menu.add(0, 3, 2, R.string.expression_variants)
            setOnMenuItemClickListener { item ->
                if (request == interactionRevision && reviewInteraction()) when (item.itemId) {
                    1 -> if (allowPersonal) onFavorite(entry, !selected)
                    2 -> if (allowPersonal) entry.customId?.let(onEdit)
                    3 -> showVariants(view, entry, request)
                }
                true
            }
            show()
        }
    }

    private fun showVariants(view: TextView, entry: EmojiEntry, request: Long) {
        variantPopup?.dismiss()
        variantPopup = EmojiVariantPopup(view, EmojiCatalog.variants(entry)) { variant ->
            if (request == interactionRevision && reviewInteraction()) onSelected(variant)
        }.also { it.show() }
    }

    class Holder(val text: ExpressionCellView) : RecyclerView.ViewHolder(text)
}
