package dev.zeroinput.ime.expressions

import dev.zeroinput.ime.concurrency.recoverable
import dev.zeroinput.userdata.EmojiHistoryRepository
import dev.zeroinput.userdata.ExpressionException
import dev.zeroinput.userdata.ExpressionFailure
import dev.zeroinput.userdata.PersonalExpression
import dev.zeroinput.userdata.PersonalExpressionRepository
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException

/** Shares one worker slot with the clipboard index. Only the latest pending panel read is useful. */
internal class ExpressionWorkQueue(
    private val worker: ExecutorService,
    private val history: () -> EmojiHistoryRepository,
    private val library: () -> PersonalExpressionRepository,
    private val current: (token: Long, generation: Long) -> Boolean,
    private val changed: () -> Unit,
    private val finished: (token: Long, generation: Long, failed: Boolean) -> Unit,
) {
    private class Write(val valid: () -> Boolean, val execute: () -> Unit)
    private val lock = Any()
    private val writes = ArrayDeque<Write>()
    private var pendingRefresh: (() -> Unit)? = null
    private var scheduled = false

    fun record(token: Long, value: String, revision: Long, generation: Long) {
        write(token, generation) { valid -> history().recordIfRevision(value, revision, valid) }
    }

    fun favorite(
        token: Long, value: String, selected: Boolean, displayed: PersonalExpression?, deletion: Long, generation: Long,
    ) {
        write(token, generation) { valid ->
            library().favorite(value, selected, deletion, displayed, valid)
            changed()
            true
        }
    }

    fun refresh(task: () -> Unit): Boolean = synchronized(lock) {
        pendingRefresh = task
        schedule().also { if (!it) pendingRefresh = null }
    }

    fun cancelRefresh() = synchronized(lock) { pendingRefresh = null }

    /** The owner advances its generation first, so the repository guard also stops any active write. */
    fun invalidate() {
        synchronized(lock) {
            pendingRefresh = null
            // Settings notifications can race the first tap under the newer generation.
            writes.removeAll { !it.valid() }
        }
    }

    private fun write(token: Long, generation: Long, operation: (() -> Boolean) -> Boolean) {
        val valid = { current(token, generation) }
        val write = Write(valid) {
            if (!valid()) return@Write
            val result = recoverable { operation(valid) }
            if ((result.exceptionOrNull() as? ExpressionException)?.failure == ExpressionFailure.CANCELLED) return@Write
            if (result.getOrNull() != false && valid()) finished(token, generation, result.isFailure)
        }
        val accepted = synchronized(lock) {
            if (!valid()) return
            if (writes.size >= MAX_PENDING_WRITES) return@synchronized false
            pendingRefresh = null
            writes.addLast(write)
            schedule().also { if (!it) writes.removeLast() }
        }
        if (!accepted && valid()) finished(token, generation, true)
    }

    private fun schedule(): Boolean {
        if (scheduled) return true
        scheduled = true
        return try {
            worker.submit { drain() }
            true
        } catch (_: RejectedExecutionException) {
            scheduled = false
            false
        }
    }

    private fun drain() {
        var continueHere: Boolean
        do {
            val task = synchronized(lock) {
                writes.removeFirstOrNull()?.execute ?: pendingRefresh.also { pendingRefresh = null }
            }
            try {
                task?.invoke()
            } finally {
                // Give a waiting clipboard read a turn. Keep working here if the executor's queue is full.
                continueHere = synchronized(lock) {
                    scheduled = false
                    val remaining = writes.isNotEmpty() || pendingRefresh != null
                    val keep = remaining && !schedule()
                    if (keep) scheduled = true
                    keep
                }
            }
        } while (continueHere)
    }

    companion object {
        const val MAX_PENDING_WRITES = 32
    }
}
