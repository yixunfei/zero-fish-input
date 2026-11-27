package dev.zeroinput.ime.textstego

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import dev.zeroinput.security.message.MessageKeyFile
import java.util.concurrent.atomic.AtomicReference

internal enum class StegoKeyFileWriteResult { WRITTEN, NOT_WRITTEN, UNCERTAIN }

/** Writes one new standalone file selected through the foreground document picker. */
internal class StegoKeyFileWrite : AutoCloseable {
    private enum class State { READY, DISPATCHED, CLOSED, CLOSED_AFTER_DISPATCH }
    private val state = AtomicReference(State.READY)
    private val signal = CancellationSignal()
    private val descriptor = AtomicReference<ParcelFileDescriptor?>()
    val hasDispatched: Boolean get() = when (state.get()) {
        State.DISPATCHED, State.CLOSED_AFTER_DISPATCH -> true
        else -> false
    }

    fun write(resolver: ContentResolver, uri: Uri, current: () -> Boolean): StegoKeyFileWriteResult {
        fun valid() = state.get().let { it == State.READY || it == State.DISPATCHED } && current()
        var bytes: ByteArray? = null
        return try {
            if (uri.scheme != "content" || !valid()) return StegoKeyFileWriteResult.NOT_WRITTEN
            val opened = resolver.openFileDescriptor(uri, "rw", signal) ?: return StegoKeyFileWriteResult.NOT_WRITTEN
            descriptor.set(opened)
            if (!valid() || opened.statSize != 0L) return StegoKeyFileWriteResult.NOT_WRITTEN
            bytes = MessageKeyFile.generate()
            if (!valid() || !state.compareAndSet(State.READY, State.DISPATCHED)) {
                return StegoKeyFileWriteResult.NOT_WRITTEN
            }
            ParcelFileDescriptor.AutoCloseOutputStream(opened).use { it.write(bytes) }
            if (valid()) StegoKeyFileWriteResult.WRITTEN else StegoKeyFileWriteResult.UNCERTAIN
        } catch (_: Exception) {
            if (hasDispatched) StegoKeyFileWriteResult.UNCERTAIN else StegoKeyFileWriteResult.NOT_WRITTEN
        }
        finally { bytes?.fill(0); close() }
    }

    override fun close() {
        state.updateAndGet { previous ->
            when (previous) {
                State.READY -> State.CLOSED
                State.DISPATCHED -> State.CLOSED_AFTER_DISPATCH
                else -> previous
            }
        }
        signal.cancel()
        runCatching { descriptor.getAndSet(null)?.close() }
    }
}
