package dev.zeroinput.ime.ai

import dev.zeroinput.ime.R
import java.util.concurrent.Executor

/** The library reload and the selected document read can finish in either order. */
internal class AiSkillPageState {
    enum class Library { LOADING, READY, FAILED }

    var library = Library.LOADING
    private var read: AiDocumentToolHandle? = null
    private var importFailed = false
    val canEdit get() = library == Library.READY && read == null
    val status: Int? get() = when {
        library == Library.FAILED -> R.string.ai_library_failed
        importFailed -> R.string.ai_skill_import_failed
        read != null || library == Library.LOADING -> R.string.ai_library_loading
        else -> null
    }

    fun clearImportError() { importFailed = false }

    fun startImport(cancellation: Executor): AiDocumentToolHandle {
        cancelImport(timedOut = false)
        return AiDocumentToolHandle(cancellation).also { read = it }
    }

    fun completeImport(handle: AiDocumentToolHandle, success: Boolean): Boolean {
        if (read !== handle) return false
        read = null
        importFailed = !success
        return true
    }

    fun cancelImport(timedOut: Boolean) {
        val previous = read
        read = null
        importFailed = timedOut && previous != null
        previous?.cancel()
    }
}
