package dev.zeroinput.ime.textstego

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import dev.zeroinput.ime.ui.CipherFormat
import dev.zeroinput.security.message.MessageKeyFile
import java.util.concurrent.atomic.AtomicBoolean

/** One temporary content URI read. Closing also revokes an in-flight provider open/pipe. */
internal class StegoKeyFileRead(private val cipherFile: CipherFileUse? = null) : AutoCloseable {
    private val active = AtomicBoolean(true)
    private val handle = StegoFileHandle()

    fun read(resolver: ContentResolver, uri: Uri, current: () -> Boolean): ByteArray? {
        fun valid() = active.get() && current()
        var result: ByteArray? = null
        return try {
            if (uri.scheme != "content" || uri.authority.isNullOrBlank() || cipherFile?.supported == false || !valid()) return null
            val opened = handle.open(resolver, uri, "r") ?: return null
            if (!valid()) return null
            ParcelFileDescriptor.AutoCloseInputStream(opened).use {
                val length = opened.statSize.takeIf { size -> size >= 0 }
                result = if (cipherFile?.format == CipherFormat.XIANYU) MessageKeyFile.sha256(it, length, ::valid)
                    else MessageKeyFile.factor(it, length, ::valid)
            }
            if (valid()) result.also { result = null } else null
        } catch (_: Exception) { null }
        finally {
            result?.fill(0)
            active.set(false)
            handle.finishOnWorker()
        }
    }

    override fun close() {
        if (active.getAndSet(false)) handle.cancel()
    }
}
