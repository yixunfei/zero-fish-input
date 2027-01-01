package dev.zeroinput.userdata

import android.content.Context
import dev.zeroinput.security.EncryptedFileStore
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.security.SecurityAliases
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicReference

/** Worker-only, serialized edits. No plaintext file or repository-level plaintext cache. */
class DictionaryEditRepository(private val store: EncryptedStore) {
    constructor(context: Context) : this(EncryptedFileStore(context, "dictionary-edits.bin", SecurityAliases.DICTIONARY_EDITS))
    private val lock = Any()
    /** Identity distinguishes two operations that both expected to claim the next generation. */
    class Revision internal constructor(
        val generation: Long,
        internal val id: String? = null,
        internal val version: Any? = null,
    )
    class Displayed internal constructor(val name: String?, val generation: Long, val resetTarget: Revision)
    class ContentChanged : IllegalStateException("Dictionary changed")
    private val versions = mutableMapOf<String, Any>()
    private val revocations = AtomicReference(Revision(0))
    // Clear revokes before waiting for the lock. A new generation is usable only once
    // every requested reset or clear has finished, even if they ran out of order.
    private var completedRevocations = 0L
    private var deletionPending = false
    fun revision(): Revision = revocations.get()
    fun generation(): Long = revision().generation
    var onPublished: () -> Unit = {}
    /** A failed reset or clear still revokes every form bound to the previous generation. */
    var onInvalidated: () -> Unit = {}

    fun read(): DictionaryEdits = synchronized(lock) {
        val expected = completedRevocations
        ensureCurrent(expected)
        load().also { ensureCurrent(expected) }
    }

    /** Capture names and per-table reset authority together. No names or entries stay in the repository. */
    fun displayed(installedIds: Collection<String>): Map<String, Displayed> = synchronized(lock) {
        val names = read().names
        val visible = installedIds.toSet()
        versions.keys.retainAll(visible)
        visible.associateWith { id ->
            val version = versions.getOrPut(id) { Any() }
            Displayed(names[id], completedRevocations, Revision(completedRevocations + 1, id, version))
        }
    }

    fun checkResetTarget(id: String, target: Revision) = synchronized(lock) {
        ensureCurrent(target.generation - 1)
        if (completedRevocations != target.generation - 1) throw CancellationException()
        if (target.id != id || versions[id] !== target.version) throw ContentChanged()
    }

    fun rename(
        id: String, name: String, expected: Long = generation(), displayedName: String? = null,
        isCurrent: () -> Boolean = { true },
    ) {
        DictionaryEditLimits.id(id)
        require(DictionaryEdits.isValidName(name)) { "Invalid dictionary name" }
        update(id, expected, isCurrent) {
            if (it.names[id] != displayedName) throw ContentChanged()
            it.copy(names = it.names + (id to name))
        }
    }

    /** Null means the form displayed no local edit. Only an addition can change its key. */
    fun save(
        entry: DictionaryEdit, expected: Long = generation(), displayed: DictionaryEdit? = null,
        isCurrent: () -> Boolean = { true },
    ) {
        require(displayed == null || (entry.dictionaryId == displayed.dictionaryId && entry.original == displayed.original))
        update(entry.dictionaryId, expected, isCurrent) { current ->
            val retained = if (displayed == null) current.entries else current.without(displayed)
            // The format rejects duplicate original and replacement keys before encryption.
            current.copy(entries = retained + entry)
        }
    }

    fun undo(displayed: DictionaryEdit, expected: Long = generation(), isCurrent: () -> Boolean = { true }) {
        update(displayed.dictionaryId, expected, isCurrent) { current ->
            current.copy(entries = current.without(displayed))
        }
    }

    private fun DictionaryEdits.without(displayed: DictionaryEdit): List<DictionaryEdit> {
        val retained = entries - displayed
        check(retained.size < entries.size) { "Dictionary entry changed" }
        return retained
    }

    fun reset(id: String, target: Revision = Revision(generation() + 1), isCurrent: () -> Boolean = { true }) {
        DictionaryEditLimits.id(id)
        if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        fun claim() {
            val previous = revision()
            if (target.generation != previous.generation + 1 || !revocations.compareAndSet(previous, target)) {
                throw CancellationException()
            }
        }
        // A confirmed restore must claim the generation while the displayed version is still current.
        if (target.id == null) claim() else synchronized(lock) {
            checkResetTarget(id, target)
            if (!isCurrent()) throw CancellationException()
            claim()
        }
        revoke(target) { expected ->
            if (completedRevocations != expected - 1) throw CancellationException()
            write(expected, isCurrent) {
                it.copy(names = it.names - id, entries = it.entries.filterNot { row -> row.dictionaryId == id })
            }
        }
    }

    fun clear() = revoke(revocations.updateAndGet { Revision(it.generation + 1) }) {
        deletionPending = true
        versions.clear()
        store.delete(deleteKey = true)
        deletionPending = false
    }

    private fun revoke(target: Revision, operation: (Long) -> Unit) {
        try {
            synchronized(lock) {
                try { operation(target.generation) } finally { completedRevocations++ }
            }
        } catch (failure: Exception) {
            onInvalidated()
            throw failure
        }
        onPublished()
    }

    private fun load(): DictionaryEdits {
        check(!deletionPending) { "Dictionary edits unavailable" }
        val bytes = store.read() ?: return DictionaryEdits()
        return try { DictionaryEditFormat.decode(bytes) } finally { bytes.fill(0) }
    }

    private fun update(id: String, expected: Long, isCurrent: () -> Boolean, transform: (DictionaryEdits) -> DictionaryEdits) {
        synchronized(lock) {
            if (expected != completedRevocations) throw CancellationException()
            write(expected, isCurrent, id, transform)
        }
        onPublished()
    }

    private fun write(
        expected: Long, isCurrent: () -> Boolean, changedId: String? = null,
        transform: (DictionaryEdits) -> DictionaryEdits,
    ) {
        ensureCurrent(expected, isCurrent)
        val bytes = DictionaryEditFormat.encode(transform(load()))
        try {
            ensureCurrent(expected, isCurrent)
            store.writeGuarded(bytes) {
                ensureCurrent(expected, isCurrent)
                // Publication can succeed even if the store fails to acknowledge it.
                if (changedId != null) versions.remove(changedId)
            }
        } finally { bytes.fill(0) }
    }

    private fun ensureCurrent(expected: Long, isCurrent: () -> Boolean = { true }) {
        if (expected != generation() || !isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        check(!deletionPending) { "Dictionary edits unavailable" }
    }
}
