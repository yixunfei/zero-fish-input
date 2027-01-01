package dev.zeroinput.ime.clipboard

import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.ime.concurrency.recoverable
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.userdata.SecureClipboardVault
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicReference

/** Owns a confirmed paste until the editor call returns. Only the main thread touches the UI. */
internal class KeyboardSecurePaste(
    private val worker: ExecutorService,
    private val post: (() -> Unit) -> Boolean,
    private val vault: SecureClipboardVault,
) {
    private val pending = AtomicReference<Read?>()

    /**
     * isBound is also checked on the worker, including inside the vault's serialization boundary.
     * A null finish result means reading failed before any editor call was attempted.
     */
    fun start(
        consent: ConfirmedSecurePaste,
        isBound: () -> Boolean,
        canDeliver: () -> Boolean,
        reset: () -> Unit,
        commit: (String) -> CommitTextResult,
        finish: (CommitTextResult?) -> Unit,
        onBusy: () -> Unit,
    ) {
        cancel()
        val request = Read()
        val generation = consent.generation
        pending.set(request)
        fun current() = pending.get() === request && generation == vault.captureGeneration() && isBound()
        fun ready() = current() && canDeliver() && pending.get() === request
        fun discard() {
            pending.compareAndSet(request, null)
            request.clear()
        }
        fun deliver() {
            try {
                val value = request.text.getAndSet(null)
                if (!ready()) return
                if (value == null) {
                    finish(null)
                    return
                }
                // Clearing preedit and writing text can each synchronously revoke or replace this request.
                reset()
                if (!ready()) return
                val result = commit(value)
                if (ready()) finish(result)
            } finally {
                discard()
            }
        }
        // A blocked read and an already posted message must both release the old view on cancellation.
        request.delivery.set(::deliver)
        try {
            request.task = worker.submit {
                var posted = false
                try {
                    if (!current()) return@submit
                    val result = recoverable { vault.read(consent.id, consent.grant, generation, ::current) }
                    request.text.set(result.getOrNull())
                    // Queue the request rather than capturing plaintext in the main-thread message.
                    if (current()) posted = post { request.delivery.getAndSet(null)?.invoke() }
                } finally {
                    if (!posted) discard()
                }
            }
        } catch (_: RejectedExecutionException) {
            try {
                if (!worker.isShutdown && ready()) onBusy()
            } finally {
                discard()
            }
        }
    }

    fun cancel() {
        val request = pending.getAndSet(null) ?: return
        request.clear()
        request.task?.cancel(true)
        BoundedExecutors.purge(worker)
    }

    private class Read {
        val text = AtomicReference<String?>()
        val delivery = AtomicReference<(() -> Unit)?>()
        var task: Future<*>? = null

        fun clear() {
            delivery.set(null)
            text.set(null)
        }
    }
}
