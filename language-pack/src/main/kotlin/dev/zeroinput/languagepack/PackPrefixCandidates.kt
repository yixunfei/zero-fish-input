package dev.zeroinput.languagepack

/** Shared immutable index: storage is linear in entries, independent of shortcut length. */
internal class PackPrefixCandidates(entries: List<Pair<String, String>>) {
    private data class RankedValue(val rank: Int, val text: String)
    private val shortcuts: List<String>
    private val leafCount: Int
    private val tree: Array<List<RankedValue>>
    val isEmpty: Boolean get() = shortcuts.isEmpty()

    init {
        val groups = entries.groupBy({ it.first }, { it.second })
        var rank = 0
        val ranked = groups.mapValues { (_, values) ->
            values.distinct().map { RankedValue(rank++, it) }.take(LIMIT)
        }
        shortcuts = groups.keys.sorted()
        var count = 1
        while (count < shortcuts.size) count *= 2
        leafCount = count
        tree = Array(leafCount * 2) { emptyList() }
        shortcuts.forEachIndexed { index, shortcut -> tree[leafCount + index] = ranked.getValue(shortcut) }
        for (node in leafCount - 1 downTo 1) tree[node] = merge(tree[node * 2], tree[node * 2 + 1])
    }

    fun hasPrefix(prefix: String): Boolean =
        shortcuts.getOrNull(boundary { it < prefix })?.startsWith(prefix) == true

    fun find(prefix: String): List<String> {
        if (prefix.isEmpty()) return emptyList()
        val first = boundary { it < prefix }
        // An exact code sorts before its extensions. Reserve its values before merging
        // the longer groups, whose original rank could otherwise fill all eight slots.
        val exact = if (shortcuts.getOrNull(first) == prefix) tree[leafCount + first] else emptyList()
        if (exact.size == LIMIT) return exact.map(RankedValue::text)
        val start = if (exact.isEmpty()) first else first + 1
        var left = start + leafCount
        var right = boundary(start) { it.startsWith(prefix) } + leafCount
        var result = emptyList<RankedValue>()
        while (left < right) {
            if (left % 2 == 1) result = merge(result, tree[left++])
            if (right % 2 == 1) result = merge(result, tree[--right])
            left /= 2
            right /= 2
        }
        if (exact.isEmpty()) return result.map(RankedValue::text)
        val candidates = exact.mapTo(ArrayList<String>(LIMIT), RankedValue::text)
        for (completion in result) {
            if (completion.text !in candidates) candidates += completion.text
            if (candidates.size == LIMIT) break
        }
        return candidates
    }

    private fun boundary(start: Int = 0, before: (String) -> Boolean): Int {
        var low = start
        var high = shortcuts.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (before(shortcuts[middle])) low = middle + 1 else high = middle
        }
        return low
    }

    // Each subtree retains its first eight distinct values in grouped dictionary order.
    private fun merge(left: List<RankedValue>, right: List<RankedValue>): List<RankedValue> {
        val result = ArrayList<RankedValue>(LIMIT)
        var first = 0
        var second = 0
        while (result.size < LIMIT && (first < left.size || second < right.size)) {
            val next = if (second >= right.size || first < left.size && left[first].rank < right[second].rank) {
                left[first++]
            } else right[second++]
            if (result.none { it.text == next.text }) result += next
        }
        return result
    }

    private companion object { const val LIMIT = 8 }
}
