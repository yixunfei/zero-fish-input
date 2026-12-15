package dev.zeroinput.userdata

import dev.zeroinput.engine.api.PersonalSuggestion
import dev.zeroinput.engine.api.PersonalSuggestionPage
import java.util.Locale
import java.util.PriorityQueue

/** Immutable, owned by the same session snapshot as the underlying terms. */
internal class ShortcutIndex(terms: List<UserTerm>) {
    private class Entry(val term: UserTerm) {
        val key = term.shortcut.lowercase(Locale.ROOT)
    }

    private class Block(val best: UserTerm, val shortest: Int)

    private val entries = terms.map(::Entry).sortedBy { it.key }
    private val blocks = Array((entries.size + BLOCK_SIZE - 1) / BLOCK_SIZE) { block ->
        val start = block * BLOCK_SIZE
        var best = entries[start].term
        var shortest = best.shortcut.length
        for (i in start + 1 until minOf(start + BLOCK_SIZE, entries.size)) {
            val term = entries[i].term
            if (compareTerms(term, best) < 0) best = term
            shortest = minOf(shortest, term.shortcut.length)
        }
        Block(best, shortest)
    }

    fun page(prefix: String, offset: Int, limit: Int): PersonalSuggestionPage {
        val rank = Comparator<UserTerm> { a, b ->
            val exact = b.shortcut.equals(prefix, ignoreCase = true)
                .compareTo(a.shortcut.equals(prefix, ignoreCase = true))
            if (exact != 0) exact else compareTerms(a, b)
        }
        val requested = offset + limit + 1
        val best = PriorityQueue(rank.reversed())
        var position = lowerBound(prefix)
        scan@ while (position < entries.size) {
            if (!entries[position].key.startsWith(prefix)) break
            val blockIndex = position / BLOCK_SIZE
            val block = blocks[blockIndex]
            val end = minOf((blockIndex + 1) * BLOCK_SIZE, entries.size)
            // Even a low-frequency exact match precedes every completion. Check the
            // original length because lowercasing a Unicode shortcut can expand it.
            if (best.size == requested && block.shortest > prefix.length &&
                rank.compare(block.best, best.element()) >= 0) {
                position = end
                continue
            }
            while (position < end) {
                val entry = entries[position++]
                if (!entry.key.startsWith(prefix)) break@scan
                if (best.size < requested) {
                    best.add(entry.term)
                } else if (rank.compare(entry.term, best.element()) < 0) {
                    best.remove()
                    best.add(entry.term)
                }
            }
        }
        val items = best.sortedWith(rank).asSequence().drop(offset).take(limit)
            .map { PersonalSuggestion(it.id, it.value, it.frequency, it.shortcut) }.toList()
        return PersonalSuggestionPage(items, best.size == requested)
    }

    private fun lowerBound(prefix: String): Int {
        var low = 0
        var high = entries.size
        while (low < high) {
            val middle = (low + high) / 2
            if (entries[middle].key < prefix) low = middle + 1 else high = middle
        }
        return low
    }

    private companion object {
        const val BLOCK_SIZE = 32

        fun compareTerms(a: UserTerm, b: UserTerm): Int {
            if (a.frequency != b.frequency) return b.frequency.compareTo(a.frequency)
            if (a.lastUsedEpochMillis != b.lastUsedEpochMillis) return b.lastUsedEpochMillis.compareTo(a.lastUsedEpochMillis)
            return a.id.compareTo(b.id)
        }
    }
}
