package dev.zeroinput.ime.clipboard

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import dev.zeroinput.ime.R
import dev.zeroinput.userdata.ClipboardFullException

class ClipboardAssemblyActivity : PrivateVaultPage() {
    private var fragments: ClipboardAssembly? = null
    // Opaque IDs preserve selection order and visible numbering, not content.
    private var original = emptyList<String>()
    private var absoluteDeadline = 0L
    private var authorizedId: String? = null
    private var newline = false
    private var overlap = false

    override fun initialize(): Boolean {
        original = intent.getStringArrayListExtra(IDS)?.toList().orEmpty()
        val expected = intent.getLongExtra(GENERATION, -1)
        intent = Intent()
        if (expected != generation || original.size !in 1..8 || original.distinct().size != original.size) return false
        fragments = ClipboardAssembly(original)
        absoluteDeadline = SystemClock.elapsedRealtime() + 120_000L
        deadline = absoluteDeadline
        return true
    }

    override fun render() {
        line(getString(R.string.assembly_title))
        if (busy) { line(getString(R.string.import_working)); return }
        val session = fragments ?: return
        if (grant != null && authorizedId != null) {
            button(getString(R.string.assembly_join, number(authorizedId.orEmpty()))) { read(authorizedId.orEmpty()) }
            return
        }
        val editing = grant == null
        for ((i, id) in session.order.withIndex()) {
            line(getString(R.string.assembly_part, number(id)))
            session.display(id)?.let(::line)
            if (editing) {
                if (!session.loaded(id)) button(R.string.clipboard_import_authenticate) { request(id) }
                if (i > 0) button(R.string.assembly_up) { session.move(id, -1); showPage() }
                if (i < session.order.lastIndex) button(R.string.assembly_down) { session.move(id, 1); showPage() }
                button(R.string.assembly_remove) { session.remove(id); showPage() }
            }
        }
        if (editing && session.canUndo()) {
            if (session.undoNeedsRead()) line(getString(R.string.assembly_undo_read))
            button(R.string.assembly_undo) { session.undo(); showPage() }
        }
        if (session.order.isEmpty() || session.order.any { !session.loaded(it) }) return
        if (editing) {
            button(if (newline) R.string.assembly_no_separator else R.string.assembly_newline) { newline = !newline; showPage() }
            button(if (overlap) R.string.assembly_restore else R.string.assembly_trial) { overlap = !overlap; showPage() }
        }
        val preview = session.preview(newline, overlap) { chars, count ->
            line(getString(R.string.assembly_omitted, String(chars, 0, count)))
        }
        if (preview == null) { line(getString(R.string.assembly_size)); return }
        try {
            line(getString(R.string.assembly_preview))
            line(String(preview))
        } finally { preview.fill('\u0000') }
        if (editing) button(R.string.assembly_auth_save) { request(null) }
        else button(R.string.assembly_save, ::save)
    }

    private fun number(id: String) = original.indexOf(id) + 1

    private fun request(id: String?) {
        authenticate {
            authorizedId = id
            deadline = minOf(absoluteDeadline, it.deadlineMillis)
        }
    }

    private fun read(id: String) {
        val session = fragments ?: return
        val auth = grant ?: return
        if (busy || authorizedId != id || session.loaded(id)) return
        grant = null
        busy = true
        val selected = session.order
        showPage()
        submit({
            val chars = try { vault.readForAssembly(id, selected, auth, generation, ::active)?.toCharArray() }
                catch (_: Exception) { null }
            runOnUiThread {
                when {
                    !active() || chars == null -> {
                        chars?.fill('\u0000')
                        finishWith(R.string.secure_clipboard_operation_failed)
                    }
                    !session.accept(id, chars) -> {
                        chars.fill('\u0000')
                        finishWith(R.string.assembly_size)
                    }
                    else -> {
                        busy = false
                        authorizedId = null
                        deadline = absoluteDeadline
                        showPage()
                    }
                }
            }
        })
    }

    private fun save() {
        val session = fragments ?: return
        val auth = grant ?: return
        if (busy || authorizedId != null) return
        val chars = session.preview(newline, overlap) ?: return finishWith(R.string.assembly_size)
        val selected = session.order
        grant = null
        busy = true
        saveStatusOnExit = R.string.import_save_unknown
        discard()
        showPage()
        submit({
            val result = try {
                vault.addAssembly(selected, chars, auth, generation, ::active)
                R.string.clipboard_import_saved
            } catch (_: ClipboardFullException) { R.string.import_full }
              catch (_: Exception) { R.string.import_save_unknown }
              finally { chars.fill('\u0000') }
            runOnUiThread { finishWith(result) }
        }, { chars.fill('\u0000'); finishWith(R.string.operation_failed) })
    }

    override fun discard() {
        fragments?.close()
        fragments = null
    }

    companion object {
        private const val IDS = "selected-ids"
        private const val GENERATION = "vault-generation"
        internal fun intent(context: Context, ids: List<String>, generation: Long): Intent =
            Intent(context, ClipboardAssemblyActivity::class.java).putStringArrayListExtra(IDS, ArrayList(ids))
                .putExtra(GENERATION, generation)
    }
}
