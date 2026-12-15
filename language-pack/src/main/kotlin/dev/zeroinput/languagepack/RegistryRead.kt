package dev.zeroinput.languagepack

import android.util.AtomicFile
import java.io.IOException
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Only an absent base and backup mean first use. AtomicFile can rename a backup during openRead. */
internal fun AtomicFile.readRegistry(maxBytes: Int): Any? {
    if (!checkRegistryFiles()) return null
    val document = try {
        openRead().use { input ->
            if (!Files.notExists(baseFile.toPath().resolveSibling(baseFile.name + ".bak"), NOFOLLOW_LINKS)) {
                throw IOException("Registry recovery incomplete")
            }
            LanguagePackManifestReader.read(input, maxBytes)
        }
    } catch (_: CharacterCodingException) {
        throw IllegalArgumentException("Invalid registry encoding")
    }
    return LanguagePackJson.parse(document)
}

internal fun AtomicFile.checkRegistryFiles(): Boolean {
    val base = baseFile.toPath()
    fun present(path: java.nio.file.Path): Boolean {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return false
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw IOException("Registry unavailable")
        return true
    }
    val committed = present(base)
    val backup = present(base.resolveSibling(baseFile.name + ".bak"))
    present(base.resolveSibling(baseFile.name + ".new"))
    return committed || backup
}
