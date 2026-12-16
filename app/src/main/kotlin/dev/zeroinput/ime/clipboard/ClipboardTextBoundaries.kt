package dev.zeroinput.ime.clipboard

import android.icu.text.BreakIterator
import dev.zeroinput.ime.BufferCharacters
import java.nio.CharBuffer
import java.util.Locale

internal fun clipboardBoundaries(text: CharArray): IntArray {
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(BufferCharacters(CharBuffer.wrap(text)))
    val points = ArrayList<Int>()
    var point = iterator.first()
    while (point != BreakIterator.DONE) {
        points.add(point)
        point = iterator.next()
    }
    return points.toIntArray()
}
