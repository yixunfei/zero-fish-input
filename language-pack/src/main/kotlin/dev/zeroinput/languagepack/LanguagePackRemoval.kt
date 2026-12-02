package dev.zeroinput.languagepack

import java.io.File

/** The explicit enabled-state entry is the commit record for a staged removal. */
internal object LanguagePackRemoval {
    private const val PREFIX = ".!remove-"
    private val stagedName = Regex("${Regex.escape(PREFIX)}([A-Za-z0-9][A-Za-z0-9._-]{0,63})")

    private val previousName = Regex("\\.remove-([A-Za-z0-9][A-Za-z0-9._-]{0,63})")

    fun remove(directory: File, commit: () -> Unit) {
        val staged = File(directory.parentFile, PREFIX + directory.name)
        check(!staged.exists() && directory.renameTo(staged))
        try {
            commit()
        } catch (failure: Exception) {
            check(staged.renameTo(directory))
            throw failure
        }
        // Garbage collection is safe to repeat after the state update, even after partial deletion.
        staged.deleteRecursively()
    }

    fun recover(parent: File, readVersion: (File) -> String, stillRegistered: (String) -> Boolean) {
        parent.listFiles().orEmpty().forEach { staged ->
            val version = stagedName.matchEntire(staged.name)?.groupValues?.get(1) ?: run {
                val old = previousName.matchEntire(staged.name)?.groupValues?.get(1) ?: return@forEach
                val replacement = LanguagePackDirectoryReplacement.backupVersion(staged.name)
                // Old uninstall stages and replacement backups could share a name. Only the
                // intact manifest identifies their owner; never guess on unreadable metadata.
                if (replacement != null) {
                    val actual = readVersion(staged)
                    if (actual == replacement) return@forEach
                    check(actual == old)
                }
                old
            }
            if (stillRegistered(version)) {
                val directory = File(parent, version)
                check(!directory.exists() && staged.renameTo(directory))
            } else {
                check(staged.deleteRecursively())
            }
        }
    }
}
