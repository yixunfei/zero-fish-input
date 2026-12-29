package dev.zeroinput.ime.management

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import dev.zeroinput.languagepack.LanguagePackInstaller
import java.io.FilterInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/** One picker read. A stalled provider must not retain the page worker, its queue or the installer lock. */
internal class ImportDocument(
    private val open: () -> InputStream,
    private val cancelOpen: () -> Unit = {},
    private val timeoutMillis: Long = 120_000,
) {
    private val claimed = AtomicBoolean()

    fun <T : Any> read(current: () -> Boolean, discard: (T) -> Unit = {}, copy: (InputStream) -> T): T {
        check(claimed.compareAndSet(false, true))
        return readers.transfer(open, cancelOpen, timeoutMillis, current, discard) { opened, checkActive ->
            // The provider may clear the interrupt flag or return bytes after the deadline.
            val guarded = object : FilterInputStream(opened) {
                override fun read(): Int {
                    checkActive()
                    return super.read().also { checkActive() }
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    checkActive()
                    return super.read(buffer, offset, length).also { checkActive() }
                }
            }
            copy(guarded)
        }
    }

    companion object {
        private val readers = DocumentWorkers("zeroinput-import")

        fun selected(resolver: ContentResolver, uri: Uri): ImportDocument {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT)
            val signal = CancellationSignal()
            return ImportDocument(open = {
                val descriptor = resolver.openAssetFileDescriptor(uri, "r", signal) ?: error("Import unavailable")
                try { descriptor.createInputStream() }
                catch (error: Throwable) {
                    descriptor.close()
                    throw error
                }
            }, cancelOpen = signal::cancel)
        }
    }
}

internal fun LanguagePackInstaller.installDocument(resolver: ContentResolver, uri: Uri, current: () -> Boolean) =
    installDocument(ImportDocument.selected(resolver, uri), current)

internal fun LanguagePackInstaller.installDocument(document: ImportDocument, current: () -> Boolean) =
    installFromDocument(current) { copy -> document.read(current, copy = copy) }
