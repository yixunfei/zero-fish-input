package dev.zeroinput.ime.management

import android.content.ContentResolver
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.CancellationSignal
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** A provider failure after dispatch may leave a partial backup. Never reopen or retry it. */
internal class UncertainBackupWrite : IOException()

internal interface BackupTarget : Closeable {
    fun openEmpty(): OutputStream
    fun verifySize(size: Int)
}

private class BackupDescriptor(private val asset: AssetFileDescriptor) : BackupTarget {
    override fun openEmpty(): OutputStream {
        check(asset.declaredLength == AssetFileDescriptor.UNKNOWN_LENGTH && asset.startOffset == 0L)
        check(asset.parcelFileDescriptor.statSize == 0L)
        return asset.createOutputStream()
    }

    override fun verifySize(size: Int) = check(asset.parcelFileDescriptor.statSize == size.toLong())
    override fun close() = asset.close()
}

internal class NewBackupDocument(
    private val open: () -> BackupTarget,
    private val cancelOpen: () -> Unit = {},
    private val timeoutMillis: Long = 120_000,
) {
    private val claimed = AtomicBoolean()

    fun write(bytes: ByteArray, current: () -> Boolean) {
        val pending = AtomicReference<ByteArray?>(bytes)
        try {
            require(bytes.isNotEmpty())
            check(claimed.compareAndSet(false, true))
            writers.transfer(open, cancelOpen, timeoutMillis, current) { target, checkActive ->
                target.openEmpty().use { output ->
                    checkActive()
                    // Claiming the bytes is the dispatch point. Revocation must never zero a live write.
                    val payload = checkNotNull(pending.getAndSet(null))
                    try { output.write(payload) } finally { payload.fill(0) }
                    checkActive()
                    output.flush()
                    target.verifySize(payload.size)
                }
            }
        } catch (failure: Exception) {
            val unwritten = pending.getAndSet(null)
            if (unwritten == null) {
                if (failure is InterruptedException) Thread.currentThread().interrupt()
                throw UncertainBackupWrite()
            }
            unwritten.fill(0)
            throw failure
        } finally {
            pending.getAndSet(null)?.fill(0)
        }
    }

    private companion object {
        val writers = DocumentWorkers("zeroinput-export")
    }
}

/** Takes ownership of the encrypted bytes, including on failure or timeout. */
internal fun writeNewBackup(resolver: ContentResolver, uri: Uri, bytes: ByteArray, current: () -> Boolean) {
    val signal = CancellationSignal()
    NewBackupDocument(open = {
        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
        BackupDescriptor(resolver.openAssetFileDescriptor(uri, "rw", signal) ?: throw IOException())
    }, cancelOpen = signal::cancel).write(bytes, current)
}
