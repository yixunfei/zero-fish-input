package dev.zeroinput.ime

import java.text.CharacterIterator

/** Synchronous ICU view. Clones share the caller's stable buffer, never a String copy. */
internal class BufferCharacters(
    private val text: CharSequence,
    private var position: Int = 0,
) : CharacterIterator {
    override fun first() = setIndex(0)
    override fun last() = setIndex((text.length - 1).coerceAtLeast(0))
    override fun current() = text.getOrElse(position) { CharacterIterator.DONE }
    override fun next() = setIndex((position + 1).coerceAtMost(text.length))
    override fun previous() = if (position == 0) CharacterIterator.DONE else setIndex(position - 1)
    override fun setIndex(index: Int): Char {
        require(index in 0..text.length)
        position = index
        return current()
    }
    override fun getBeginIndex() = 0
    override fun getEndIndex() = text.length
    override fun getIndex() = position
    override fun clone(): CharacterIterator = BufferCharacters(text, position)
}
