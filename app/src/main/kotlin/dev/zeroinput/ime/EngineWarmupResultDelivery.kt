package dev.zeroinput.ime

import dev.zeroinput.ime.concurrency.recoverable

/**
 * Owns a prepared warm-up result while it is waiting for the IME owner thread.
 *
 * A Handler callback can be removed during service destruction after the
 * worker has already detached the result from [EngineWarmupCoordinator].  The
 * delivery object closes that orphaned result and makes replacement/rejection
 * paths explicit. At most one Runnable is queued, and it consumes the
 * highest offered ticket. Only the callback that still owns a result may hand it to
 * the service; PreparedInputEngine makes the final close idempotent after a
 * successful controller handoff.
 */
internal class EngineWarmupResultDelivery(
    private val post: (Runnable) -> Boolean,
    private val ready: () -> Boolean = { true },
    private val removePosted: ((Runnable) -> Unit)? = null,
    private val deliver: (EngineWarmupResult) -> Unit,
) : AutoCloseable {
    private val lock = Any()
    private var pending: EngineWarmupResult? = null
    private var delivering: EngineWarmupResult? = null
    private var latestTicket = Long.MIN_VALUE
    private var deliveryRunnable: Runnable? = null
    private var closed = false

    /** Adoption may synchronously reenter the owner's request check. */
    fun holds(ticket: Long): Boolean = synchronized(lock) {
        pending?.ticket == ticket || delivering?.ticket == ticket
    }

    /** Offers one result and coalesces delivery onto the owner thread. */
    fun offer(result: EngineWarmupResult) {
        var accepted = false
        var replaced: EngineWarmupResult? = null
        var runnableToPost: Runnable? = null
        synchronized(lock) {
            if (pending === result || delivering === result) return
            if (!closed && result.ticket > latestTicket) {
                latestTicket = result.ticket
                replaced = pending
                pending = result
                accepted = true
                if (deliveryRunnable == null) runnableToPost = newDelivery()
            }
        }

        closePrepared(replaced)
        if (!accepted) {
            closePrepared(result)
            return
        }
        val runnable = runnableToPost ?: return
        postDelivery(runnable)
    }

    /** A cancelled worker can still offer a result after its final ticket check. */
    fun discardThrough(ticket: Long) = detach(ticket)

    override fun close() = detach(null)

    private fun detach(through: Long?) {
        val (orphan, runnable) = synchronized(lock) {
            if (closed) return
            if (through == null) {
                closed = true
            } else {
                latestTicket = maxOf(latestTicket, through)
                if ((pending?.ticket ?: return) > through) return
            }
            pending.also { pending = null } to deliveryRunnable.also { deliveryRunnable = null }
        }
        try { runnable?.let { recoverable { removePosted?.invoke(it) } } }
        finally { closePrepared(orphan) }
    }

    /** Owner thread resumes a deferred handoff after its composition ends. */
    fun resume() {
        val runnable: Runnable? = synchronized(lock) {
            if (closed || pending == null || deliveryRunnable != null) null else newDelivery()
        }
        if (runnable != null) postDelivery(runnable)
    }

    private fun newDelivery(): Runnable = object : Runnable {
        override fun run() = deliverPending(this)
    }.also { deliveryRunnable = it }

    private fun deliverPending(callback: Runnable) {
        val result = synchronized(lock) {
            if (closed || deliveryRunnable !== callback) return
            deliveryRunnable = null
            pending.also {
                pending = null
                delivering = it
            }
        }
        if (result == null) return

        // The controller may transfer the wrapped engine, in which case the
        // wrapper's close is a no-op.  Keeping this finally block means a
        // callback failure cannot leak a native session.
        try {
            if (recoverable(ready).getOrDefault(false)) deliver(result)
        } finally {
            synchronized(lock) { if (delivering === result) delivering = null }
            closePrepared(result)
        }
    }

    private fun postDelivery(runnable: Runnable) {
        var posted = false
        try { posted = recoverable { post(runnable) }.getOrDefault(false) }
        finally { if (!posted) cancelPostedDelivery(runnable) }
    }

    private fun cancelPostedDelivery(runnable: Runnable) {
        val orphan = synchronized(lock) {
            if (deliveryRunnable !== runnable) return
            deliveryRunnable = null
            pending.also { pending = null }
        }
        try { recoverable { removePosted?.invoke(runnable) } }
        finally { closePrepared(orphan) }
    }

    private fun closePrepared(result: EngineWarmupResult?) {
        (result as? EngineWarmupResult.Prepared)?.engine?.close()
    }
}
