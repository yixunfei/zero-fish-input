package dev.zeroinput.ime.ui

import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dev.zeroinput.engine.api.Candidate

data class ShapeChoice(val character: String, val pinyin: String = "", val meaning: String = "")

internal class ShapeLookupPanelView(context: Context) : LinearLayout(context) {
    var onChoice: (Int, String, () -> Boolean) -> Unit = { _, _, _ -> }
    var onReset: () -> Unit = {}

    private var appearance = ExpandedCandidateAppearance()
    private var choices = emptyList<ShapeChoice>()
    private var currentQuery = ""
    private var currentSeed: String? = null
    private var renderRevision = 0L
    private val separators = CandidateSeparators()
    private val grid = GridLayoutManager(context, 1)
    private val candidates = ShapeAdapter()
    private val status = TextView(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val detail = TextView(context).apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        textSize = 18f
        setPadding(dp(12), dp(8), dp(12), dp(8))
    }
    private val detailPane = android.widget.ScrollView(context).apply { addView(detail); isVisible = false }
    private val reset = panelIconButton(context, R.drawable.ic_expression_close, R.string.shape_reset) {
        if (!dismissDetail()) onReset()
    }
    private val queryRow = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(status, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(reset, LayoutParams(dp(48), dp(48)))
    }
    private val list = RecyclerView(context).apply {
        layoutManager = grid
        adapter = candidates
        itemAnimator = null
        setHasFixedSize(true)
        isSaveEnabled = false
        addItemDecoration(separators)
    }

    init {
        orientation = VERTICAL
        isSaveEnabled = false
        addView(queryRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        addView(detailPane, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        // Cancelling posted clicks alone leaves a held button able to click on release.
        reset.isPressed = false
    }

    private fun showDetail(choice: ShapeChoice) {
        cancelPendingInputEvents()
        list.stopScroll()
        val meaning = choice.meaning.ifEmpty { context.getString(R.string.shape_meaning_missing) }
        detail.text = listOf(choice.character, choice.pinyin, meaning).joinToString("\n")
        detailPane.scrollTo(0, 0)
        detailPane.isVisible = true
        list.isVisible = false
        reset.isVisible = true
    }

    fun dismissDetail(): Boolean {
        if (!detailPane.isVisible) return false
        cancelPendingInputEvents()
        detailPane.isVisible = false
        detail.text = ""
        list.isVisible = true
        return true
    }

    fun render(query: String, seed: String?, choices: List<ShapeChoice>, loading: Boolean, failed: Boolean) {
        // Loading and publishing the same query keep the reset action unchanged.
        if (!dismissDetail() && (query != currentQuery || seed != currentSeed)) cancelPendingInputEvents()
        currentQuery = query
        currentSeed = seed
        status.text = when {
            failed -> context.getString(R.string.shape_failed)
            loading -> context.getString(R.string.shape_loading)
            choices.isEmpty() -> context.getString(R.string.shape_empty)
            seed != null -> seed
            query.isNotEmpty() -> query
            else -> context.getString(R.string.shape_choose_radical)
        }
        reset.isVisible = seed != null || query.isNotEmpty()
        val previousCount = this.choices.size
        this.choices = choices
        renderRevision++
        val retainedCount = minOf(previousCount, choices.size)
        candidates.notifyItemRangeChanged(0, retainedCount)
        if (previousCount > retainedCount) candidates.notifyItemRangeRemoved(retainedCount, previousCount - retainedCount)
        if (choices.size > retainedCount) candidates.notifyItemRangeInserted(retainedCount, choices.size - retainedCount)
        list.scrollToPosition(0)
    }

    fun applyAppearance(value: ExpandedCandidateAppearance) {
        if (appearance == value) return
        appearance = value
        separators.enabled = value.separators
        updateColumns(list.width)
        candidates.notifyItemRangeChanged(0, candidates.itemCount)
        list.invalidateItemDecorations()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val inline = MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            MeasureSpec.getSize(heightMeasureSpec) < dp(48) + dp(PanelSizePolicy.LOOKUP_ROW_DP)
        updateColumns(arrangeLookup(MeasureSpec.getSize(widthMeasureSpec), inline, queryRow, list, detailPane))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun updateColumns(width: Int) {
        grid.spanCount = if (appearance.layout == ExpandedCandidateLayout.LIST) 1
            else (width / dp(appearance.density.minimumWidth)).coerceAtLeast(1)
    }

    private inner class ShapeAdapter : RecyclerView.Adapter<ShapeHolder>() {
        override fun getItemCount(): Int = choices.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ShapeHolder =
            ShapeHolder(CandidateItemView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                setSingleLine(false)
                ellipsize = null
            })

        override fun onBindViewHolder(holder: ShapeHolder, position: Int) {
            val choice = choices[position]
            val revision = renderRevision
            holder.cell.apply {
                applyExpandedAppearance(appearance)
                bind(Candidate("$revision:${choice.character}", choice.character), position, highlighted = false)
                val reading = choice.pinyin
                if (reading.isNotEmpty()) {
                    val label = "${choice.character}\n$reading"
                    text = SpannableString(label).apply {
                        setSpan(RelativeSizeSpan(0.67f), choice.character.length + 1, length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                contentDescription = "${choice.character} ${choice.pinyin}".trimEnd()
                onHold = if (choice.pinyin.isEmpty()) null else ({
                    if (isShown && renderRevision == revision && choices.getOrNull(holder.bindingAdapterPosition) == choice) {
                        showDetail(choice)
                    }
                })
                onSelected = { index ->
                    // The editor can synchronously replace this list or show a definition.
                    fun current() = isShown && renderRevision == revision && holder.bindingAdapterPosition == index
                    if (current()) onChoice(index, choice.character, ::current)
                }
            }
        }

        override fun onViewRecycled(holder: ShapeHolder) {
            holder.cell.clear()
        }
    }

    private class ShapeHolder(val cell: CandidateItemView) : RecyclerView.ViewHolder(cell)

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value).toInt()
}
