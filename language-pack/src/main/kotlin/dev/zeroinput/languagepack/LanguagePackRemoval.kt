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
        discard(staged)
    }

    // After the state update, cleanup can be retried without undoing the removal.
    private fun discard(staged: File): Boolean = recoverable { staged.deleteRecursively() }.getOrDefault(false)

    /** Versions with committed removals that still occupy their staging location. */
    fun recover(parent: File, readVersion: (File) -> String, stillRegistered: (String) -> Boolean): Set<String> = buildSet {
        parent.packEntries().forEach { staged ->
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
                return@forEach
            }
            // A partial deletion could erase the only manifest distinguishing an older
            // removal from a replacement backup. Disambiguate before deleting any files.
            val retired = if (LanguagePackDirectoryReplacement.backupVersion(staged.name) != null) {
                val target = File(parent, PREFIX + version)
                check(!target.exists() && staged.renameTo(target))
                target
            } else staged
            if (!discard(retired)) add(version)
        }
    }
}
