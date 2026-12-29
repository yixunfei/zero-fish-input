package dev.zeroinput.ime.textstego

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import dev.zeroinput.ime.concurrency.BoundedExecutors
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Cancellation can block in provider IPC, even when the caller only closes a pipe. */
internal class StegoFileHandle(private val cleanup: Executor = cancellationWorker) {
    private val claimed = AtomicBoolean()
    private val signal = CancellationSignal()
    private val descriptor = AtomicReference<ParcelFileDescriptor?>()

    fun open(resolver: ContentResolver, uri: Uri, mode: String): ParcelFileDescriptor? {
        if (!claimed.compareAndSet(false, true)) return null
        return resolver.openFileDescriptor(uri, mode, signal)?.also { descriptor.set(it) }
    }

    /** Called after the owner has revoked authorization, never waits for an open or close. */
    fun cancel() {
        if (claimed.compareAndSet(false, true)) return
        try {
            cleanup.execute {
                val opened = descriptor.getAndSet(null)
                runCatching { if (opened != null) opened.close() else signal.cancel() }
            }
        } catch (_: RejectedExecutionException) {
            // The source worker still owns the descriptor and closes even a late open in finally.
        }
    }

    fun finishOnWorker() {
        runCatching { descriptor.getAndSet(null)?.close() }
    }

    private companion object {
        val cancellationWorker = BoundedExecutors.singleThread("zeroinput-message-cancel", 1, idleTimeoutMillis = 15_000)
    }
}
