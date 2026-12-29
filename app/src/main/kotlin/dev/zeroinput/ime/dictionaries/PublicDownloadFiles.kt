package dev.zeroinput.ime.dictionaries

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.CancellationException

/** All public download workers in the app process share the application cache. */
internal object PublicDownloadFiles {
    private val prepared = mutableSetOf<File>()
    private val staged = Regex("""download-[0-9]{1,20}\.tmp""")
    private val previous = Regex(
        """(?:catalog|public-download)-[0-9]{1,20}\.tmp|resource-catalog-[0-9]{1,20}\.json|""" +
            """(?:public-builtin|resource-download)-[0-9]{1,20}\.zip"""
    )

    fun <T> use(cache: File, operation: (File) -> T): T {
        val file = create(cache)
        return try { operation(file) } finally { file.delete() }
    }

    // Finish recovery before any caller can stage a file. Never hold this lock over a download.
    @Synchronized private fun create(cache: File): File {
        val root = cache.canonicalFile
        val directory = File(root, "public-downloads")
        check(directory.mkdirs() || Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS))
        if (root !in prepared) {
            clean(directory, staged)
            clean(root, previous)
            prepared.add(root)
        }
        return File.createTempFile("download-", ".tmp", directory)
    }

    private fun clean(directory: File, names: Regex) {
        Files.newDirectoryStream(directory.toPath()).use { entries ->
            for (entry in entries) {
                if (Thread.currentThread().isInterrupted) throw CancellationException()
                if (names.matches(entry.fileName.toString()) && Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    Files.deleteIfExists(entry)
                }
            }
        }
    }
}
