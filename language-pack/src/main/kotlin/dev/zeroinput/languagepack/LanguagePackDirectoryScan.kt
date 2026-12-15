package dev.zeroinput.languagepack

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.concurrent.CancellationException

internal fun checkPackScanActive() {
    if (Thread.currentThread().isInterrupted) throw CancellationException()
}

/** A missing installation root is normal on first use. Failed listings cannot prove absence. */
internal fun File.packEntries(allowMissing: Boolean = false): Array<File> {
    checkPackScanActive()
    listFiles()?.let { return it }
    if (allowMissing && Files.notExists(toPath(), NOFOLLOW_LINKS)) return emptyArray()
    throw IOException("Unable to list language packs")
}
