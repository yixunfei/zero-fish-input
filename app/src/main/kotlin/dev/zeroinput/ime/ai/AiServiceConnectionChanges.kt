package dev.zeroinput.ime.ai

import java.util.concurrent.CopyOnWriteArrayList

/** UI observers read the latest port after a change, independently of task or snapshot revocation. */
internal class AiServiceConnectionChanges(private val post: (() -> Unit) -> Boolean) {
    private val observers = CopyOnWriteArrayList<() -> Unit>()

    fun observe(listener: () -> Unit): AutoCloseable {
        observers += listener
        return AutoCloseable { observers -= listener }
    }

    fun publish() {
        // Resolve subscribers on delivery so a queued update never retains a stopped Activity.
        if (observers.isNotEmpty()) post { observers.forEach { it() } }
    }

    fun clear() = observers.clear()
}
