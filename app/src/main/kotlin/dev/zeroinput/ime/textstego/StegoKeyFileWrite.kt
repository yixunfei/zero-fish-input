package dev.zeroinput.ime.textstego

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import dev.zeroinput.security.message.MessageKeyFile
import java.util.concurrent.atomic.AtomicReference

internal enum class StegoKeyFileWriteResult { WRITTEN, NOT_WRITTEN, UNCERTAIN }

/** Writes one new standalone file selected through the foreground document picker. */
internal class StegoKeyFileWrite(private val handle: StegoFileHandle = StegoFileHandle()) : AutoCloseable {
    private enum class State { READY, DISPATCHED, CLOSED, CLOSED_AFTER_DISPATCH }
    private val state = AtomicReference(State.READY)
    val hasDispatched: Boolean get() = when (state.get()) {
        State.DISPATCHED, State.CLOSED_AFTER_DISPATCH -> true
        else -> false
    }

    fun write(resolver: ContentResolver, uri: Uri, current: () -> Boolean): StegoKeyFileWriteResult {
        fun valid() = state.get().let { it == State.READY || it == State.DISPATCHED } && current()
        var bytes: ByteArray? = null
        return try {
            if (uri.scheme != "content" || !valid()) return StegoKeyFileWriteResult.NOT_WRITTEN
            val opened = handle.open(resolver, uri, "rw") ?: return StegoKeyFileWriteResult.NOT_WRITTEN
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
        finally {
            bytes?.fill(0)
            revoke()
            handle.finishOnWorker()
        }
    }

    override fun close() {
        if (revoke()) handle.cancel()
    }

    private fun revoke(): Boolean = state.compareAndSet(State.READY, State.CLOSED) ||
        state.compareAndSet(State.DISPATCHED, State.CLOSED_AFTER_DISPATCH)
}
