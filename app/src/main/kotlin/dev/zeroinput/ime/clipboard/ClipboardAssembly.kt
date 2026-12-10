package dev.zeroinput.ime.clipboard

import dev.zeroinput.userdata.SecureClipboardVault

/** Exact adjacent overlap. The prefix table also enumerates shorter valid seams. */
private fun safeOverlap(left: CharArray, right: CharArray, leftBreaks: () -> BooleanArray, rightBreaks: () -> BooleanArray): Int {
    if (left.isEmpty() || right.isEmpty()) return 0
    val prefix = IntArray(right.size)
    var matched = 0
    for (i in 1 until right.size) {
        while (matched > 0 && right[matched] != right[i]) matched = prefix[matched - 1]
        if (right[matched] == right[i]) matched++
        prefix[i] = matched
    }
    matched = 0
    for (char in left) {
        while (matched > 0 && (matched == right.size || right[matched] != char)) matched = prefix[matched - 1]
        if (right[matched] == char) matched++
    }
    if (matched == 0) return 0
    val leftBoundaries = leftBreaks()
    val rightBoundaries = rightBreaks()
    while (matched > 0 && !(leftBoundaries[left.size - matched] && rightBoundaries[matched])) {
        matched = prefix[matched - 1]
    }
    return matched
}

internal class ClipboardAssembly(
    ids: List<String>,
    private val maximumUnits: Int = SecureClipboardVault.MAX_VALUE_LENGTH,
    private val boundaries: (CharArray) -> IntArray = ::clipboardBoundaries,
) : AutoCloseable {
    init { require(ids.size in 1..8 && ids.distinct().size == ids.size) }
    var order: List<String> = ids.toList()
        private set
    private var undoOrder: List<String>? = null
    private val parts = mutableMapOf<String, Part>()
    private val undoReleased = mutableSetOf<String>()
    /** Produces the immutable UI copy; the page detaches its text views when the session ends. */
    fun display(id: String): String? = parts[id]?.let { String(it.text) }
    fun loaded(id: String) = id in parts

    /** Takes ownership only on success. Retained undo text is released if needed to meet the aggregate cap. */
    fun accept(id: String, chars: CharArray): Boolean {
        val activeUnits = order.sumOf { parts[it]?.text?.size ?: 0 }
        if (id !in order || loaded(id) || chars.isEmpty() || activeUnits + chars.size > maximumUnits) return false
        val retainedUnits = parts.values.sumOf { it.text.size }
        if (retainedUnits + chars.size > maximumUnits) {
            // Keep the one-step undo order, but release removed plaintext before it
            // can cause a valid active fragment to exceed the aggregate memory cap.
            undoOrder.orEmpty().filter { it !in order }.forEach { removed ->
                if (parts.remove(removed)?.also(Part::close) != null) undoReleased += removed
            }
        }
        parts[id] = Part(chars, boundaries)
        return true
    }

    fun move(id: String, by: Int) {
        val i = order.indexOf(id)
        if (i < 0 || i + by !in order.indices) return
        edit(order.toMutableList().apply { removeAt(i); add(i + by, id) })
    }

    fun remove(id: String) { if (id in order) edit(order - id) }

    private fun edit(next: List<String>) {
        undoOrder = order
        undoReleased.clear()
        order = next
        forgetRemoved()
    }

    fun canUndo() = undoOrder != null
    fun undoNeedsRead() = undoReleased.any { it in undoOrder.orEmpty() && it !in order && !loaded(it) }
    fun undo() {
        order = undoOrder ?: return
        undoOrder = null
        undoReleased.clear()
        forgetRemoved()
    }

    private fun forgetRemoved() {
        for (id in parts.keys.toList()) if (id !in order && id !in undoOrder.orEmpty()) parts.remove(id)?.close()
    }

    fun preview(newline: Boolean, overlap: Boolean,
                omitted: (CharArray, Int) -> Unit = { _, _ -> }): CharArray? {
        if (order.isEmpty() || order.any { !loaded(it) }) return null
        val chunks = order.map { parts.getValue(it) }
        val offsets = IntArray(chunks.size)
        if (overlap) for (i in 1 until chunks.size) {
            val left = chunks[i - 1]
            val right = chunks[i]
            offsets[i] = safeOverlap(left.text, right.text, { left.boundaries }, { right.boundaries })
        }
        val size = chunks.sumOf { it.text.size } - offsets.sum() + if (newline) chunks.size - 1 else 0
        if (size > SecureClipboardVault.MAX_VALUE_LENGTH) return null
        val result = CharArray(size)
        var at = 0
        for ((i, part) in chunks.withIndex()) {
            val chunk = part.text
            if (offsets[i] > 0) omitted(chunk, offsets[i])
            if (i > 0 && newline) result[at++] = '\n'
            chunk.copyInto(result, at, offsets[i])
            at += chunk.size - offsets[i]
        }
        return result
    }

    override fun close() {
        parts.values.forEach(Part::close)
        parts.clear()
        order = emptyList()
        undoOrder = null
        undoReleased.clear()
    }

    private class Part(val text: CharArray, findBoundaries: (CharArray) -> IntArray) {
        val boundaries by lazy(LazyThreadSafetyMode.NONE) {
            BooleanArray(text.size + 1).also { points -> findBoundaries(text).forEach { points[it] = true } }
        }
        fun close() = text.fill('\u0000')
    }
}
