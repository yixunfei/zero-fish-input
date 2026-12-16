package dev.zeroinput.ime.input

internal enum class CursorUpdate { ACKNOWLEDGED, IGNORED, MOVED }

/** Tracks acknowledgements of our own edits; unexpected cursor updates revoke the anchor. */
internal class EditorSelectionState(start: Int, end: Int) {
    data class Selection(val start: Int, val end: Int, val composingStart: Int = -1, val composingEnd: Int = -1)
    data class CommitRange(val start: Int, val end: Int)

    private var predicted = Selection(start, end)
    private var observed = predicted
    private var reported = observed
    // Losing the cursor prediction does not prove the host removed a selection or span.
    // Keep only these guards across unknown(), never the old ranges or read authority.
    var mayHaveSelection = start >= 0 && end >= 0 && start != end
        private set
    private var mayHaveComposition = false
    private var earlierCursorReports = 0
    private var evictedCursorReports = 0
    // A host-reported span locates a replacement but does not grant permission to erase it.
    private var ownsPreedit = false
    private val pending = ArrayDeque<Selection>()
    private val acknowledged = ArrayDeque<Selection>()
    private val discardedCompositions = ArrayDeque<DiscardedComposition>()
    private val unanchored = ArrayDeque<Pair<Int, Boolean>>()
    private var committed: CommitRange? = null

    fun replaced(length: Int, composing: Boolean) {
        committed = null
        // Android can install the span before its first cursor callback. A failed
        // clear or finish then leaves surrounding deletion aimed before the span.
        if (composing && length > 0) mayHaveComposition = true
        val start = insertionStart()
        if (start == null || length > Int.MAX_VALUE - start) {
            if (predicted.start >= 0 && predicted.end >= 0) unknown()
            trimUnanchored()
            unanchored.addLast(length to composing)
            return
        }
        val end = start + length
        ownsPreedit = composing && length > 0
        predicted = if (ownsPreedit) Selection(end, end, start, end) else Selection(end, end)
        if (pending.size == 32) recordDiscarded(pending.removeFirst())
        pending.addLast(predicted)
        if (!composing && length > 0) committed = CommitRange(start, end)
    }

    fun updated(start: Int, end: Int, composingStart: Int = -1, composingEnd: Int = -1,
        previousStart: Int = -1, previousEnd: Int = -1): CursorUpdate {
        val next = Selection(start, end, composingStart, composingEnd)
        val update = updateCursor(next, previousStart, previousEnd)
        if (update != CursorUpdate.IGNORED) {
            // An acknowledged edit supersedes the evicted history. Ambiguous reports
            // have already been transferred to the independent Backspace guard.
            evictedCursorReports = 0
            val knownSelection = start >= 0 && end >= 0
            if (knownSelection) mayHaveSelection = start != end
            if (composingStart != -1 || composingEnd != -1) {
                mayHaveComposition = true
                if (composingStart >= 0 && composingEnd > composingStart) earlierCursorReports = 0
            } else if (knownSelection && pending.isEmpty() && unanchored.isEmpty()) {
                // A collapsed cursor can still belong to a commit sent before the lost span.
                if (start == end && earlierCursorReports > 0) earlierCursorReports--
                else {
                    earlierCursorReports = 0
                    mayHaveComposition = false
                }
            }
        }
        // A remote editor may reset after rejecting an edit. Its continuous reported chain
        // still matters even if the speculative cursor ignores a delayed update. A new
        // accepted anchor can start a chain, but cannot itself prove a missing transition.
        val continuesReport = previousStart >= 0 && previousEnd >= 0 &&
            reported.start == previousStart && reported.end == previousEnd
        if (continuesReport || update != CursorUpdate.IGNORED) reported = next
        return update
    }

    private fun updateCursor(next: Selection, previousStart: Int, previousEnd: Int): CursorUpdate {
        // The platform callback has no editor token. Reject unrelated known
        // origins before they can acknowledge or change this session's state.
        if (!acceptsPrevious(previousStart, previousEnd)) return CursorUpdate.IGNORED
        val previous = observed
        observed = next
        if (unanchored.isNotEmpty() && anchorUnknownSelection()) return CursorUpdate.ACKNOWLEDGED
        // Android coalesces updates. The composing range distinguishes a final
        // commit from an earlier preedit with the same cursor position.
        val expected = pending.lastIndexOf(observed)
        if (expected >= 0) {
            // Clearing a preedit returns to the cursor of the preceding commit.
            // Its earlier callback can arrive while the host is rejecting the clear.
            if (expected == pending.lastIndex && expected >= 1 && observed.composingStart < 0) {
                protectUnreportedPreedit(pending.indexOf(observed))
            }
            repeat(expected + 1) { remember(pending.removeFirst()) }
            return CursorUpdate.ACKNOWLEDGED
        }
        // Late updates must not end a newer composition or displace its cursor.
        val alreadySeen = observed in acknowledged &&
            (previousStart != predicted.start || previousEnd != predicted.end)
        if (alreadySeen || isDelayedCursorMove(previousStart, previousEnd) ||
            isDelayedComposingAcknowledgement(previousStart, previousEnd)) {
            observed = previous
            return CursorUpdate.IGNORED
        }
        if (observed == predicted) return CursorUpdate.ACKNOWLEDGED
        predicted = observed
        ownsPreedit = false
        discardExpectations()
        return CursorUpdate.MOVED
    }

    fun verifiedRange(length: Int): CommitRange? = committed?.takeIf {
        pending.isEmpty() && observed == Selection(it.end, it.end) && it.end - it.start == length
    }

    fun expectedCommitRange(length: Int): CommitRange? {
        // Android can report dispatch success for a prior edit the host rejected.
        // Only an observed replacement origin can confirm a later write.
        val start = reported.replacementStart()
        if (start < 0 || length <= 0 || start > Int.MAX_VALUE - length) return null
        return CommitRange(start, start + length)
    }

    fun reportedSelection(): Selection = reported

    /** A synchronous cursor move may already have retired the replacement we just dispatched. */
    fun expectsPreedit(): Boolean = ownsPreedit ||
        unanchored.lastOrNull()?.let { (length, composing) -> composing && length > 0 } == true

    /** Only the adapter that still owns the preceding span may roll back a refused replacement. */
    fun restorePreeditAfterRejection(): Boolean {
        if (unanchored.isNotEmpty()) {
            val (length, composing) = unanchored.getOrNull(unanchored.size - 2) ?: return false
            if (!composing || length <= 0) return false
            unanchored.removeLast()
        } else {
            // A synchronous report may already have consumed the attempted replacement.
            if (pending.lastOrNull() !== predicted) return false
            val previous = pending.getOrNull(pending.size - 2) ?: observed
            if (previous.composingStart < 0 || previous.composingEnd <= previous.composingStart ||
                previous.start != previous.composingEnd || previous.end != previous.start) return false
            pending.removeLast()
            predicted = previous
            ownsPreedit = true
        }
        // Keep delayed acknowledgements for typing, never a learning or reconversion receipt.
        reported = Selection(-1, -1)
        committed = null
        return true
    }

    fun confirmsCommit(range: CommitRange, before: Selection, oldStart: Int, oldEnd: Int): Boolean {
        return followsObservation(before, oldStart, oldEnd) && before.replacementStart() == range.start &&
            reported == Selection(range.end, range.end)
    }

    fun confirmsComposition(length: Int, before: Selection, oldStart: Int, oldEnd: Int): Boolean {
        return followsObservation(before, oldStart, oldEnd) && reported.composingStart >= 0 &&
            reported.composingEnd - reported.composingStart == length &&
            reported.start == reported.composingEnd && reported.start == reported.end
    }

    private fun followsObservation(before: Selection, oldStart: Int, oldEnd: Int): Boolean =
        oldStart >= 0 && oldEnd >= 0 && before.start == oldStart && before.end == oldEnd && before != reported

    private fun Selection.replacementStart(): Int = when {
        start < 0 || end < 0 -> -1
        composingStart == -1 && composingEnd == -1 -> minOf(start, end)
        composingStart >= 0 && composingEnd > composingStart -> composingStart
        else -> -1
    }

    fun hasCommitAt(start: Int, length: Int): Boolean =
        committed?.let { it.start == start && it.end - it.start == length } == true

    /** Android replaces a composing region before considering the selection. */
    fun insertionStart(): Int? = predicted.replacementStart().takeIf { it >= 0 }

    /** Registers a selection that may be acknowledged synchronously by Android. */
    fun expectSelection(position: Int) {
        if (position < 0) return
        predicted = Selection(position, position)
        if (pending.size == 32) recordDiscarded(pending.removeFirst())
        pending.addLast(predicted)
        ownsPreedit = false
        committed = null
    }

    fun acknowledgedSelection(): Selection? = observed.takeIf {
        pending.isEmpty() && it == predicted && it.start >= 0 && it.end >= 0 && it.start != it.end
    }

    fun selectedLength(): Int? = acknowledgedSelection()?.let { kotlin.math.abs(it.end - it.start) }

    fun requiresHostBackspace(): Boolean {
        val range = acknowledgedSelection() ?: return mayHaveSelection || mayHaveComposition
        // Empty commit replaces the composing region. Surrounding deletion can start
        // before that region, even when the cursor lies outside it.
        return mayHaveComposition && (range.composingStart != minOf(range.start, range.end) ||
            range.composingEnd != maxOf(range.start, range.end))
    }

    fun acknowledgedCursor(): Int? = observed.start.takeIf {
        pending.isEmpty() && observed == predicted && it >= 0 && it == observed.end
    }

    fun reopened(range: CommitRange) {
        committed = null
        mayHaveComposition = true
        predicted = Selection(range.end, range.end, range.start, range.end)
        if (pending.size == 32) recordDiscarded(pending.removeFirst())
        pending.addLast(predicted)
        ownsPreedit = true
    }

    /** Register the no-span selection before Android can synchronously acknowledge it. */
    fun finishComposition() {
        ownsPreedit = false
        if (predicted.start < 0 || predicted.end < 0) {
            unanchored.lastOrNull()?.let { (length, _) ->
                trimUnanchored()
                unanchored.addLast(length to false)
            }
            return
        }
        if (predicted.composingStart < 0 && predicted.composingEnd < 0) return
        predicted = Selection(predicted.start, predicted.end)
        if (pending.size == 32) recordDiscarded(pending.removeFirst())
        pending.addLast(predicted)
    }
    fun invalidate() { committed = null }
    fun unknown() {
        discardExpectations()
        ownsPreedit = false
        predicted = Selection(-1, -1)
        observed = predicted
        reported = observed
    }

    private fun trimUnanchored() {
        if (unanchored.size < 32) return
        val (length, composing) = unanchored.removeFirst()
        if (!composing || length == 0) recordEvictedCursor()
    }

    private fun recordEvictedCursor() {
        if (evictedCursorReports < Int.MAX_VALUE) evictedCursorReports++
    }

    // Losing the origin or clearing a span can make a delayed commit look current.
    // Count possible reports even after their positions have left the bounded queues.
    private fun protectUnreportedPreedit(first: Int = 0) {
        if (!mayHaveComposition) return
        val anchored = pending.indexOfLast { it.composingStart >= 0 }
        val unknown = unanchored.indexOfLast { (length, composing) -> composing && length > 0 }
        if (anchored < 0 && unknown < 0) return
        var count = earlierCursorReports.toLong()
        if (first == 0 || pending.getOrNull(anchored)?.composingStart == observed.start) {
            count += evictedCursorReports
        }
        for (index in first until anchored) if (pending[index].composingStart < 0) count++
        for (index in 0 until unknown) {
            val (length, composing) = unanchored[index]
            if (!composing || length == 0) count++
        }
        earlierCursorReports = count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun discardExpectations() {
        protectUnreportedPreedit()
        evictedCursorReports = 0
        committed = null
        pending.clear()
        acknowledged.clear()
        discardedCompositions.clear()
        // A move also retires edits sent before the host supplied its first cursor.
        unanchored.clear()
    }

    private fun anchorUnknownSelection(): Boolean {
        if (observed.start < 0 || observed.start != observed.end) return false
        val expectations = unanchored.toList()
        if (observed.composingStart < 0 && observed.composingEnd < 0 &&
            expectations.lastOrNull()?.second == false) {
            // A final cursor alone cannot prove where an unknown edit began.
            // Keep normal typing anchored, but do not authorize reconversion.
            predicted = observed
            ownsPreedit = false
            protectUnreportedPreedit()
            unanchored.clear()
            return true
        }
        val match = expectations.indexOfLast { (length, composing) ->
            composing && observed.composingStart >= 0 &&
                observed.composingEnd - observed.composingStart == length &&
                observed.start == observed.composingEnd
        }
        if (match < 0) return false
        val origin = observed.composingStart
        pending.clear()
        expectations.take(match + 1).filter { it.second && it.first in 1..(Int.MAX_VALUE - origin) }.forEach { (length, _) ->
            remember(Selection(origin + length, origin + length, origin, origin + length))
        }
        var cursor = observed.start
        var activeComposition = true
        expectations.drop(match + 1).forEach { (length, composing) ->
            val start = if (activeComposition) origin else cursor
            if (length > Int.MAX_VALUE - start) {
                // The earlier span was acknowledged, but later edits have no usable anchor.
                unknown()
                return true
            }
            cursor = start + length
            pending.addLast(Selection(cursor, cursor,
                if (composing && length > 0) start else -1,
                if (composing && length > 0) cursor else -1))
            activeComposition = composing && length > 0
        }
        val (latestLength, latestComposing) = expectations.last()
        predicted = pending.lastOrNull() ?: observed
        ownsPreedit = latestComposing && latestLength > 0
        if (!latestComposing && latestLength > 0) {
            committed = CommitRange(predicted.start - latestLength, predicted.start)
        }
        unanchored.clear()
        return true
    }

    private fun remember(selection: Selection) {
        if (acknowledged.size == 32) acknowledged.removeFirst()
        acknowledged.addLast(selection)
    }

    private fun acceptsPrevious(start: Int, end: Int): Boolean {
        if (start < 0 || end < 0 || observed.start < 0 || observed.end < 0) return true
        fun Selection.matches() = this.start == start && this.end == end
        return observed.matches() || predicted.matches() || pending.any { it.matches() } ||
            acknowledged.any { it.matches() } || discardedCompositions.any {
                start == end && (start == it.origin || start in it.firstEnd..it.lastEnd)
            }
    }

    private fun isDelayedComposingAcknowledgement(previousStart: Int, previousEnd: Int): Boolean {
        return previousStart >= 0 && previousEnd >= 0 &&
            (previousStart != predicted.start || previousEnd != predicted.end) &&
            observed.composingEnd == observed.start && observed.start == observed.end &&
            discardedCompositions.any { discarded ->
                observed.composingStart == discarded.origin && observed.start in discarded.firstEnd..discarded.lastEnd
            }
    }

    private fun isDelayedCursorMove(previousStart: Int, previousEnd: Int): Boolean {
        val origin = predicted.composingStart
        return origin >= 0 && previousStart == origin && previousEnd == origin &&
            predicted.start > origin && observed.composingStart < 0 && observed.composingEnd < 0 &&
            observed.start == observed.end && observed.start <= origin
    }

    private fun recordDiscarded(selection: Selection) {
        if (selection.composingStart < 0) {
            recordEvictedCursor()
            return
        }
        if (selection.composingEnd != selection.start || selection.start != selection.end) return
        val last = discardedCompositions.lastOrNull()
        if (last?.origin == selection.composingStart) {
            discardedCompositions.removeLast()
            discardedCompositions.addLast(last.copy(firstEnd = minOf(last.firstEnd, selection.start),
                lastEnd = maxOf(last.lastEnd, selection.start)))
        } else {
            if (discardedCompositions.size == 32) discardedCompositions.removeFirst()
            discardedCompositions.addLast(DiscardedComposition(selection.composingStart, selection.start, selection.start))
        }
    }

    private data class DiscardedComposition(val origin: Int, val firstEnd: Int, val lastEnd: Int)
}
