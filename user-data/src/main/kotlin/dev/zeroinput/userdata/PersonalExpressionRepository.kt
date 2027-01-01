package dev.zeroinput.userdata

import android.content.Context
import dev.zeroinput.security.EncryptedFileStore
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.security.SecurityAliases
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** Background-only operations. Plaintext snapshots are owned by the visible caller, never cached here. */
class PersonalExpressionRepository(
    private val store: EncryptedStore,
    private val exportCipher: EncryptedExportCipher = KeyStoreExportCipher(SecurityAliases.EXPRESSIONS_EXPORT),
) {
    constructor(context: Context) : this(
        EncryptedFileStore(context, "personal-expressions.bin", SecurityAliases.EXPRESSIONS),
        KeyStoreExportCipher(SecurityAliases.EXPRESSIONS_EXPORT),
    )

    private val lock = Any()
    private val deletionGeneration = DeletionGeneration()
    private val edits = AtomicLong()

    fun generation(): Long = deletionGeneration.get()
    fun revision(): Long = edits.get() + generation()

    fun read(): PersonalExpressions = snapshot().data

    /** Creates a device-bound encrypted export; plaintext is kept only in memory. */
    fun exportEncrypted(expected: Long = generation(), isCurrent: () -> Boolean = { true }): ByteArray = synchronized(lock) {
        ensureCurrent(expected, isCurrent)
        exportCipher.encryptBackup(PersonalExpressionFormat.encode(load()), EXPORT_ASSOCIATED_DATA) {
            ensureCurrent(expected, isCurrent)
        }
    }

    /** Merges a device-bound export into the local custom expressions. */
    fun importEncrypted(bytes: ByteArray, expected: Long = generation(), isCurrent: () -> Boolean = { true }): Int {
        if (bytes.size > ExpressionLimits.BYTES + ENVELOPE_OVERHEAD) fail(ExpressionFailure.INVALID)
        val imported = exportCipher.decodeBackup(
            bytes, EXPORT_ASSOCIATED_DATA,
            checkActive = { synchronized(lock) { ensureCurrent(expected, isCurrent) } },
            invalid = { fail(ExpressionFailure.CORRUPT) },
            decode = PersonalExpressionFormat::decode,
        )
        update(expected, isCurrent) { current ->
            val existing = current.custom.associateBy { it.value }.toMutableMap()
            imported.custom.forEach { item ->
                if (item.value !in existing) existing[item.value] = item.copy(id = UUID.randomUUID().toString())
            }
            if (existing.size > ExpressionLimits.CUSTOM) fail(ExpressionFailure.CAPACITY)
            val favorites = current.favorites + imported.favorites
            if (favorites.size > ExpressionLimits.FAVORITES) fail(ExpressionFailure.CAPACITY)
            PersonalExpressions(existing.values.toList(), favorites)
        }
        return imported.custom.size
    }

    fun snapshot(expected: Long = generation(), isCurrent: () -> Boolean = { true }): PersonalExpressionSnapshot =
        synchronized(lock) {
            ensureCurrent(expected, isCurrent)
            val version = revision()
            val data = load()
            ensureCurrent(expected, isCurrent)
            PersonalExpressionSnapshot(data, version)
        }

    fun save(
        displayed: PersonalExpression?, value: String, name: String, keywords: String, group: String,
        expected: Long = generation(), isCurrent: () -> Boolean = { true },
    ): PersonalExpression {
        val entry = PersonalExpression(displayed?.id ?: UUID.randomUUID().toString(), value, name.trim(), keywords.trim(), group)
        ExpressionLimits.validate(entry)
        update(expected, isCurrent) { current ->
            if (displayed != null && displayed !in current.custom) fail(ExpressionFailure.ENTRY_CHANGED)
            if (current.custom.any { it.value == value && it != displayed }) fail(ExpressionFailure.DUPLICATE)
            val custom = if (displayed == null) current.custom + entry
                else current.custom.map { if (it.id == displayed.id) entry else it }
            val favorites = if (displayed != null && displayed.value != value && displayed.value in current.favorites) {
                current.favorites.mapTo(linkedSetOf()) { if (it == displayed.value) value else it }
            } else current.favorites
            PersonalExpressions(custom, favorites)
        }
        return entry
    }

    fun remove(displayed: PersonalExpression, expected: Long = generation(), isCurrent: () -> Boolean = { true }) {
        update(expected, isCurrent) { current ->
            if (displayed !in current.custom) fail(ExpressionFailure.ENTRY_CHANGED)
            current.copy(custom = current.custom - displayed, favorites = current.favorites - displayed.value)
        }
    }

    fun favorite(
        value: String, selected: Boolean, expected: Long = generation(),
        displayed: PersonalExpression? = null, isCurrent: () -> Boolean = { true },
    ) {
        if (!ExpressionLimits.validText(value)) fail(ExpressionFailure.INVALID)
        update(expected, isCurrent) { current ->
            // An IME toggle requires the same custom entry and the state shown before the tap.
            if (displayed != null && (displayed.value != value || displayed !in current.custom ||
                    (value in current.favorites) == selected)) fail(ExpressionFailure.ENTRY_CHANGED)
            current.copy(favorites = if (selected) current.favorites + value else current.favorites - value)
        }
    }

    /** Invalidates queued operations before waiting for any active encrypted write. */
    fun clear() {
        deletionGeneration.clear(lock) {
            var failure: Throwable? = null
            try {
                store.delete(deleteKey = true)
            } catch (error: Throwable) {
                failure = error
            }
            try {
                if (exportCipher.hasKey()) exportCipher.deleteKey()
            } catch (error: Throwable) {
                failure = failure?.also { it.addSuppressed(error) } ?: error
            }
            if (failure != null) {
                fail(ExpressionFailure.STORAGE)
            }
        }
    }

    private fun update(expected: Long, isCurrent: () -> Boolean, change: (PersonalExpressions) -> PersonalExpressions) {
        synchronized(lock) {
            ensureCurrent(expected, isCurrent)
            val updated = change(load())
            val bytes = PersonalExpressionFormat.encode(updated)
            try {
                ensureCurrent(expected, isCurrent)
                store.writeGuarded(bytes) { ensureCurrent(expected, isCurrent) }
                edits.incrementAndGet()
            } catch (error: ExpressionException) {
                throw error
            } catch (_: Exception) {
                fail(ExpressionFailure.STORAGE)
            } finally {
                bytes.fill(0)
            }
        }
    }

    private fun load(): PersonalExpressions {
        if (deletionGeneration.blocked) fail(ExpressionFailure.STORAGE)
        val bytes = try { store.read() } catch (_: Exception) { fail(ExpressionFailure.STORAGE) }
            ?: return PersonalExpressions()
        return try { PersonalExpressionFormat.decode(bytes) } finally { bytes.fill(0) }
    }

    private fun ensureCurrent(expected: Long, isCurrent: () -> Boolean) {
        if (!isCurrent() || Thread.currentThread().isInterrupted || expected != generation()) fail(ExpressionFailure.CANCELLED)
        if (deletionGeneration.blocked) fail(ExpressionFailure.STORAGE)
    }

    private fun fail(reason: ExpressionFailure): Nothing = throw ExpressionException(reason)

    private companion object {
        val EXPORT_ASSOCIATED_DATA = "zeroinput-expression-export-v1".toByteArray(StandardCharsets.UTF_8)
        const val ENVELOPE_OVERHEAD = 64
    }
}
