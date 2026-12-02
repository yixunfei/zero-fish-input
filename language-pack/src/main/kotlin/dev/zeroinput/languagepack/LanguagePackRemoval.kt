package dev.zeroinput.languagepack

import java.io.File

/** The explicit enabled-state entry is the commit record for a staged removal. */
internal object LanguagePackRemoval {
    private val stagedName = Regex("\\.remove-([A-Za-z0-9][A-Za-z0-9._-]{0,63})")

    fun remove(directory: File, commit: () -> Unit) {
        val staged = File(directory.parentFile, ".remove-${directory.name}")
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

    fun recover(parent: File, stillRegistered: (String) -> Boolean) {
        parent.listFiles().orEmpty().forEach { staged ->
            val version = stagedName.matchEntire(staged.name)?.groupValues?.get(1) ?: return@forEach
            if (stillRegistered(version)) {
                val directory = File(parent, version)
                check(!directory.exists() && staged.renameTo(directory))
            } else {
                check(staged.deleteRecursively())
            }
        }
    }
}
