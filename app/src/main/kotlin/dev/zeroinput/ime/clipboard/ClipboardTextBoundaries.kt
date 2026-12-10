package dev.zeroinput.ime.clipboard

import android.icu.text.BreakIterator
import java.text.CharacterIterator
import java.util.Locale

internal fun clipboardBoundaries(text: CharArray): IntArray {
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(ClipboardCharacters(text))
    val points = ArrayList<Int>()
    var point = iterator.first()
    while (point != BreakIterator.DONE) {
        points.add(point)
        point = iterator.next()
    }
    return points.toIntArray()
}

/** Iterator clones share the caller-owned buffer during this synchronous analysis. */
private class ClipboardCharacters(
    private val text: CharArray,
    private var position: Int = 0,
) : CharacterIterator {
    override fun first() = setIndex(0)
    override fun last() = setIndex((text.size - 1).coerceAtLeast(0))
    override fun current() = text.getOrElse(position) { CharacterIterator.DONE }
    override fun next() = setIndex((position + 1).coerceAtMost(text.size))
    override fun previous() = if (position == 0) CharacterIterator.DONE else setIndex(position - 1)
    override fun setIndex(index: Int): Char {
        require(index in 0..text.size)
        position = index
        return current()
    }
    override fun getBeginIndex() = 0
    override fun getEndIndex() = text.size
    override fun getIndex() = position
    override fun clone(): CharacterIterator = ClipboardCharacters(text, position)
}
