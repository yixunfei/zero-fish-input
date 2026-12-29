package dev.zeroinput.ime.dictionaries

import dev.zeroinput.userdata.DictionaryEditRepository
import java.util.concurrent.CancellationException

/** The original task owns its final refresh. Other resets and global clears still revoke it. */
internal class DictionaryEditChanges(private var seen: Long) {
    private var ownReset: DictionaryEditRepository.Revision? = null

    fun prepareReset(displayed: DictionaryEditRepository.Displayed): DictionaryEditRepository.Revision {
        seen = maxOf(seen, displayed.generation)
        return displayed.resetTarget.also { ownReset = it }
    }

    fun shouldReload(revision: DictionaryEditRepository.Revision): Boolean {
        if (revision.generation <= seen) return false
        seen = revision.generation
        return revision !== ownReset
    }
}

internal class IncompleteDictionaryRestore(cause: Exception) : Exception("Dictionary restore incomplete", cause)
internal class DictionaryRestoreConflict(val bundledRestored: Boolean) : Exception("Dictionary edits changed")

internal fun restoreDictionaryOriginal(
    edits: DictionaryEditRepository,
    id: String,
    target: DictionaryEditRepository.Revision,
    current: () -> Boolean,
    restoreBundled: (() -> Unit)?,
) {
    if (!current()) throw CancellationException()
    try {
        edits.checkResetTarget(id, target)
    } catch (_: DictionaryEditRepository.ContentChanged) {
        throw DictionaryRestoreConflict(bundledRestored = false)
    }
    if (!current()) throw CancellationException()
    restoreBundled?.invoke()
    try {
        edits.reset(id, target, current)
    } catch (_: DictionaryEditRepository.ContentChanged) {
        throw DictionaryRestoreConflict(bundledRestored = restoreBundled != null)
    } catch (failure: Exception) {
        if (restoreBundled == null || failure is InterruptedException || failure is CancellationException) throw failure
        throw IncompleteDictionaryRestore(failure)
    }
}
