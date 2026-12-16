package dev.zeroinput.userdata

import android.content.Context
import dev.zeroinput.security.EncryptedFileStore
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.security.SecurityAliases
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicLong

/** Worker-only, serialized edits. No plaintext file or repository-level plaintext cache. */
class DictionaryEditRepository(private val store: EncryptedStore) {
    constructor(context: Context) : this(EncryptedFileStore(context, "dictionary-edits.bin", SecurityAliases.DICTIONARY_EDITS))
    private val lock = Any()
    private val generation = AtomicLong()
    // Revocation precedes lock acquisition. A new generation is usable only once
    // every requested reset or clear has finished, even if they ran out of order.
    private var completedRevocations = 0L
    private var deletionPending = false
    fun generation(): Long = generation.get()
    var onPublished: () -> Unit = {}

    fun read(): DictionaryEdits = synchronized(lock) {
        val expected = completedRevocations
        ensureCurrent(expected)
        load().also { ensureCurrent(expected) }
    }

    fun rename(id: String, name: String, expected: Long = generation(), isCurrent: () -> Boolean = { true }) {
        DictionaryEditLimits.id(id)
        DictionaryEditLimits.text(name, 160)
        update(expected, isCurrent) { it.copy(names = it.names + (id to name)) }
    }

    fun save(entry: DictionaryEdit, expected: Long = generation(), isCurrent: () -> Boolean = { true }) {
        update(expected, isCurrent) { current ->
            val entries = current.entries.filterNot { it.dictionaryId == entry.dictionaryId && it.key == entry.key } + entry
            require(entries.none { other -> other !== entry && other.dictionaryId == entry.dictionaryId &&
                other.replacement != null && entry.replacement != null &&
                other.replacement.text == entry.replacement.text && other.replacement.reading == entry.replacement.reading
            }) { "Duplicate dictionary edit" }
            current.copy(entries = entries)
        }
    }

    fun undo(id: String, key: String, expected: Long = generation(), isCurrent: () -> Boolean = { true }) {
        update(expected, isCurrent) { current ->
            current.copy(entries = current.entries.filterNot { it.dictionaryId == id && it.key == key })
        }
    }

    fun replaceAddition(
        old: DictionaryEdit, value: DictionaryEdit, expected: Long = generation(), isCurrent: () -> Boolean = { true },
    ) {
        require(old.original == null && value.original == null && old.dictionaryId == value.dictionaryId)
        update(expected, isCurrent) { current ->
            current.copy(entries = current.entries.filterNot { it.dictionaryId == old.dictionaryId && it.key == old.key } + value)
        }
    }

    fun reset(id: String, isCurrent: () -> Boolean = { true }) {
        DictionaryEditLimits.id(id)
        if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        revoke { expected ->
            if (completedRevocations != expected - 1) throw CancellationException()
            write(expected, isCurrent) {
                it.copy(names = it.names - id, entries = it.entries.filterNot { row -> row.dictionaryId == id })
            }
        }
    }

    fun clear() = revoke {
        deletionPending = true
        store.delete(deleteKey = true)
        deletionPending = false
    }

    private fun revoke(operation: (Long) -> Unit) {
        val expected = generation.incrementAndGet()
        synchronized(lock) {
            try { operation(expected) } finally { completedRevocations++ }
        }
        onPublished()
    }

    private fun load(): DictionaryEdits {
        check(!deletionPending) { "Dictionary edits unavailable" }
        val bytes = store.read() ?: return DictionaryEdits()
        return try { DictionaryEditFormat.decode(bytes) } finally { bytes.fill(0) }
    }

    private fun update(expected: Long, isCurrent: () -> Boolean, transform: (DictionaryEdits) -> DictionaryEdits) {
        synchronized(lock) {
            if (expected != completedRevocations) throw CancellationException()
            write(expected, isCurrent, transform)
        }
        onPublished()
    }

    private fun write(expected: Long, isCurrent: () -> Boolean, transform: (DictionaryEdits) -> DictionaryEdits) {
        ensureCurrent(expected, isCurrent)
        val bytes = DictionaryEditFormat.encode(transform(load()))
        try {
            ensureCurrent(expected, isCurrent)
            store.writeGuarded(bytes) { ensureCurrent(expected, isCurrent) }
        } finally { bytes.fill(0) }
    }

    private fun ensureCurrent(expected: Long, isCurrent: () -> Boolean = { true }) {
        if (expected != generation() || !isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        check(!deletionPending) { "Dictionary edits unavailable" }
    }
}
