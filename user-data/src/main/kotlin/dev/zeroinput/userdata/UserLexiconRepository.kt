package dev.zeroinput.userdata

import android.content.Context
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.LearnedSuggestionSource
import dev.zeroinput.engine.api.PersonalFrequencyStore
import dev.zeroinput.engine.api.PersonalFrequencyLookup
import dev.zeroinput.engine.api.PersonalSuggestion
import dev.zeroinput.engine.api.PersonalizationStore
import dev.zeroinput.engine.api.PagedPersonalizationStore
import dev.zeroinput.engine.api.PersonalSuggestionPage
import dev.zeroinput.engine.api.WeightedTerm
import dev.zeroinput.security.EncryptedFileStore
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.security.SecurityAliases
import dev.zeroinput.userdata.UserLexiconFormat.MAX_FREQUENCY
import dev.zeroinput.userdata.UserLexiconFormat.MAX_SHORTCUT_LENGTH
import dev.zeroinput.userdata.UserLexiconFormat.MAX_TERMS
import dev.zeroinput.userdata.UserLexiconFormat.MAX_VALUE_LENGTH
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.CopyOnWriteArrayList

const val MAX_LEXICON_BACKUP_BYTES = UserLexiconFormat.MAX_IMPORT_BYTES + dev.zeroinput.security.AES_GCM_MAX_OVERHEAD_BYTES

/** All methods that access the store must run on a background worker. */
class UserLexiconRepository(
    private val store: EncryptedStore,
    private val exportCipher: EncryptedExportCipher = KeyStoreExportCipher(SecurityAliases.USER_DATA_EXPORT),
    private val readingMatches: (String, String) -> Boolean = { _, _ -> false },
) : LearnedSuggestionSource, PagedPersonalizationStore, PersonalFrequencyStore {
    constructor(context: Context, readingMatches: (String, String) -> Boolean = { _, _ -> false }) : this(EncryptedFileStore(
        context = context,
        fileName = "user-lexicon.bin",
        keyAlias = SecurityAliases.USER_DATA,
    ), KeyStoreExportCipher(SecurityAliases.USER_DATA_EXPORT), readingMatches)

    private val lock = Any()
    private val generation = AtomicLong(0L)
    private val session = java.util.concurrent.atomic.AtomicReference<SessionIndexes?>(null)
    private var persistedSize: Int? = null
    private class SessionIndexes { @Volatile var snapshot: Indexes? = null }
    private class Indexes(val terms: List<UserTerm>, val shortcuts: Map<InputLanguage, List<IndexedTerm>>,
        val frequencies: PersonalFrequencyLookup, val byLanguage: Map<InputLanguage, List<UserTerm>>,
        val sorted: List<UserTerm>)
    private var deletionPending = false
    private val writeFailureListeners = CopyOnWriteArrayList<(Throwable) -> Unit>()
    @Volatile private var writeFailure: UserDictionaryFailure? = null

    fun warmUp(current: () -> Boolean) = synchronized(lock) {
        if (!current()) return@synchronized
        val slot = SessionIndexes()
        session.set(slot)
        try {
            if (current()) indexes()
        } catch (failure: Throwable) {
            session.compareAndSet(slot, null)
            throw failure
        } finally {
            if (!current()) session.compareAndSet(slot, null)
        }
    }

    /** Detach the complete session snapshot without waiting for worker I/O. */
    fun releaseSnapshot() { session.set(null) }

    override fun suggestions(prefix: String, limit: Int): List<WeightedTerm> =
        suggestionsFor(prefix, InputLanguage.ENGLISH, limit).map { WeightedTerm(it.text, it.frequency) }

    override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int): List<PersonalSuggestion> =
        suggestionPage(prefix, language, 0, limit).items

    override fun suggestionPage(prefix: String, language: InputLanguage, offset: Int, limit: Int): PersonalSuggestionPage =
        synchronized(lock) {
            require(limit in 0..MAX_SUGGESTION_LIMIT)
            require(offset in 0..MAX_TERMS)
            val normalized = prefix.trim().lowercase(Locale.ROOT)
            if (normalized.isEmpty() || limit == 0) return@synchronized PersonalSuggestionPage()
            val indexed = indexes().shortcuts[language].orEmpty()
            val start = firstShortcutAtLeast(indexed, normalized)
            val rank = compareByDescending<UserTerm> { it.shortcut.equals(normalized, ignoreCase = true) }.then(termRank)
            val requested = offset + limit + 1
            val best = java.util.PriorityQueue(rank.reversed())
            for (position in start until indexed.size) {
                val entry = indexed[position]
                if (!entry.shortcut.startsWith(normalized)) break
                if (best.size < requested) {
                    best.add(entry.term)
                } else if (rank.compare(entry.term, best.element()) < 0) {
                    best.remove()
                    best.add(entry.term)
                }
            }
            val values = best.sortedWith(rank).asSequence().drop(offset)
                .map { PersonalSuggestion(it.id, it.value, it.frequency, it.shortcut) }
                .toList()
            PersonalSuggestionPage(values.take(limit), values.size > limit)
        }

    /**
     * Exact-value frequency lookup for association reranking.  Like every
     * other store access here it must run on a background worker; the IME
     * input thread reaches this data only through the queued adapter's
     * prepared cache.
     */
    override fun frequenciesFor(words: List<String>, language: InputLanguage): Map<String, Int> =
        frequencyLookupSnapshot().frequenciesFor(words, language)

    override fun frequencyLookupSnapshot(): PersonalFrequencyLookup = synchronized(lock) {
        indexes().frequencies
    }

    fun list(language: InputLanguage? = null): List<UserTerm> = synchronized(lock) {
        val index = indexes()
        if (language != null) index.byLanguage[language].orEmpty() else index.sorted
    }

    fun addPhrase(
        shortcut: String,
        value: String,
        language: InputLanguage,
        frequency: Int = 1,
        expected: Long = generation(),
        isCurrent: () -> Boolean = { true },
    ): UserTerm {
        val cleanShortcut = UserLexiconFormat.validateShortcut(shortcut)
        val cleanValue = UserLexiconFormat.validateValue(value)
        require(frequency in 1..MAX_FREQUENCY)
        return synchronized(lock) {
            ensureCurrent(expected)
            val current = loadTerms().toMutableList()
            val index = findPhrase(current, cleanShortcut, cleanValue, language)
            if (index < 0 && current.size >= MAX_TERMS) capacityExceeded()
            val now = System.currentTimeMillis()
            val term = if (index >= 0) current[index].copy(lastUsedEpochMillis = now) else {
                UserTerm(UUID.randomUUID().toString(), cleanShortcut, cleanValue, language, frequency, now)
            }
            val updated = if (index >= 0) term.copy(frequency = frequency.coerceAtLeast(term.frequency)) else term
            if (index >= 0) current[index] = updated else current += updated
            persist(current, expected, isCurrent)
            updated
        }
    }

    /** Management queries run on a worker and expose at most one bounded page. */
    fun search(shortcutPrefix: String, language: InputLanguage? = null, limit: Int = 50): List<UserTerm> =
        searchPage(shortcutPrefix, language, 0, limit).items

    fun searchPage(query: String, language: InputLanguage? = null, offset: Int = 0, limit: Int = 50): UserTermPage {
        require(limit in 1..MAX_SUGGESTION_LIMIT && offset in 0..MAX_TERMS)
        require(query.length <= MAX_SHORTCUT_LENGTH)
        val normalized = query.trim().lowercase(Locale.ROOT)
        val reading = normalized.filterNot { it == ' ' || it == '\'' }
        return synchronized(lock) {
            val index = indexes()
            val source = if (language == null) index.sorted else index.byLanguage[language].orEmpty()
            val page = source.asSequence().filter { term ->
                if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
                normalized.isEmpty() || term.shortcut.lowercase(Locale.ROOT).startsWith(normalized) ||
                    term.value.startsWith(normalized, ignoreCase = true) ||
                    term.language == InputLanguage.CHINESE && reading.isNotEmpty() && readingMatches(term.value, reading)
            }.drop(offset).take(limit + 1).toList()
            UserTermPage(page.take(limit), page.size > limit)
        }
    }
    fun updatePhrase(
        id: String,
        shortcut: String,
        value: String,
        language: InputLanguage,
        frequency: Int,
        expected: Long = generation(),
        isCurrent: () -> Boolean = { true },
    ): UserTerm {
        val cleanShortcut = UserLexiconFormat.validateShortcut(shortcut)
        val cleanValue = UserLexiconFormat.validateValue(value)
        require(frequency in 1..MAX_FREQUENCY)
        return synchronized(lock) {
            ensureCurrent(expected)
            val current = loadTerms().toMutableList()
            val index = current.indexOfFirst { it.id == id }
            if (index < 0) throw UserDictionaryException(UserDictionaryFailure.INVALID_FORMAT)
            val duplicate = current.any {
                it.id != id && it.shortcut.equals(cleanShortcut, ignoreCase = true) &&
                    it.value == cleanValue && it.language == language
            }
            if (duplicate) throw UserDictionaryException(UserDictionaryFailure.INVALID_FORMAT)
            val updated = current[index].copy(
                shortcut = cleanShortcut,
                value = cleanValue,
                language = language,
                frequency = frequency,
                lastUsedEpochMillis = System.currentTimeMillis(),
            )
            current[index] = updated
            persist(current, expected, isCurrent)
            updated
        }
    }

    override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) {
        if (learningAllowed) learnIfCurrent(shortcut, value, language) { true }
    }

    override fun learnIfCurrent(shortcut: String, value: String, language: InputLanguage, current: () -> Boolean) {
        val isCurrent = current
        if (!isCurrent()) return
        val expected = generation.get()
        val cleanShortcut = shortcut.trim().lowercase(Locale.ROOT)
        val cleanValue = value.trim()
        val minimumValueLength = if (language == InputLanguage.CHINESE) 1 else 2
        if (!isLearnable(cleanShortcut, 1, MAX_SHORTCUT_LENGTH) ||
            !isLearnable(cleanValue, minimumValueLength, MAX_VALUE_LENGTH)) return
        synchronized(lock) {
            if (expected != generation.get()) return
            val current = loadTerms().toMutableList()
            val index = findPhrase(current, cleanShortcut, cleanValue, language)
            val now = System.currentTimeMillis()
            val old = current.getOrNull(index)
            val term = old?.copy(frequency = (old.frequency + 1).coerceAtMost(MAX_FREQUENCY), lastUsedEpochMillis = now)
                ?: UserTerm(UUID.randomUUID().toString(), cleanShortcut, cleanValue, language, 1, now)
            if (index >= 0) current[index] = term else current += term
            var removed = old
            if (current.size > MAX_TERMS) {
                current.sortWith(compareByDescending<UserTerm> { it.frequency }.thenByDescending { it.lastUsedEpochMillis })
                removed = current.removeAt(current.lastIndex)
                if (removed === term) return
            }
            persistLearning(current, expected, removed, term, isCurrent)
        }
    }

    override fun recordUse(id: String, learningAllowed: Boolean) {
        if (learningAllowed) recordUseIfCurrent(id) { true }
    }

    override fun recordUseIfCurrent(id: String, current: () -> Boolean) {
        val isCurrent = current
        if (!isCurrent()) return
        val expected = generation.get()
        synchronized(lock) {
            if (expected != generation.get()) return
            val current = loadTerms().toMutableList()
            val index = current.indexOfFirst { it.id == id }
            if (index < 0) return
            val old = current[index]
            current[index] = old.copy(
                frequency = (old.frequency + 1).coerceAtMost(MAX_FREQUENCY),
                lastUsedEpochMillis = System.currentTimeMillis(),
            )
            persistLearning(current, expected, old, current[index], isCurrent)
        }
    }

    fun remove(id: String, expected: Long = generation(), isCurrent: () -> Boolean = { true }): Boolean {
        return synchronized(lock) {
            ensureCurrent(expected)
            val current = loadTerms().toMutableList()
            val removed = current.removeAll { it.id == id }
            if (removed) persist(current, expected, isCurrent)
            removed
        }
    }

    override fun clear() {
        // Advance before waiting for an in-flight write so earlier waiting updates cannot revive data.
        generation.incrementAndGet()
        synchronized(lock) {
            releaseSnapshot()
            persistedSize = null
            deletionPending = true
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
                deletionPending = true
                throw failure
            }
            deletionPending = false
            writeFailure = null
        }
    }

    /**
     * Test-only plaintext export; callers own and must wipe the returned bytes.
     * The JSON library's intermediate String remains subject to garbage collection.
     */
    fun exportJson(): ByteArray = synchronized(lock) {
        UserLexiconFormat.serialize(loadTerms()).toString().toByteArray(StandardCharsets.UTF_8)
    }

    fun generation(): Long = generation.get()

    /** Returns a device-bound encrypted export. */
    fun exportEncrypted(expected: Long = generation(), isCurrent: () -> Boolean = { true }): ByteArray = synchronized(lock) {
        ensureCurrent(expected)
        check(isCurrent())
        val plaintext = UserLexiconFormat.serialize(loadTerms()).toString().toByteArray(StandardCharsets.UTF_8)
        try {
            ensureCurrent(expected)
            check(isCurrent())
            exportCipher.encrypt(plaintext, EXPORT_ASSOCIATED_DATA)
        } finally {
            plaintext.fill(0)
        }
    }

    /** Imports only payloads produced by [exportEncrypted]. */
    fun importEncrypted(bytes: ByteArray, replace: Boolean, expected: Long = generation(), isCurrent: () -> Boolean = { true }): Int {
        if (bytes.size > MAX_LEXICON_BACKUP_BYTES) {
            throw UserDictionaryException(UserDictionaryFailure.IMPORT_TOO_LARGE)
        }
        ensureCurrent(expected)
        check(isCurrent())
        val plaintext = try {
            exportCipher.decrypt(bytes, EXPORT_ASSOCIATED_DATA)
        } catch (_: Exception) {
            throw UserDictionaryException(UserDictionaryFailure.INVALID_FORMAT)
        }
        return try {
            if (plaintext.size > UserLexiconFormat.MAX_IMPORT_BYTES) {
                throw UserDictionaryException(UserDictionaryFailure.IMPORT_TOO_LARGE)
            }
            val imported = UserLexiconFormat.parse(plaintext)
            synchronized(lock) {
                ensureCurrent(expected)
                val target = if (replace) linkedMapOf() else loadTerms().associateByTo(linkedMapOf(), UserLexiconFormat::identity)
                for (candidate in imported) {
                    val identity = UserLexiconFormat.identity(candidate)
                    val existing = target[identity]
                    if (existing == null && target.size >= MAX_TERMS) capacityExceeded()
                    target[identity] = candidate.copy(id = existing?.id ?: UUID.randomUUID().toString())
                }
                persist(target.values.toList(), expected, isCurrent)
            }
            imported.size
        } finally {
            plaintext.fill(0)
        }
    }

    fun lastWriteFailure(): UserDictionaryFailure? = writeFailure

    fun addWriteFailureListener(listener: (UserDictionaryFailure) -> Unit): AutoCloseable {
        val wrapper: (Throwable) -> Unit = {
            val failure = writeFailure ?: UserDictionaryFailure.WRITE_FAILED
            listener(failure)
        }
        writeFailureListeners += wrapper
        return AutoCloseable { writeFailureListeners -= wrapper }
    }

    fun importJson(bytes: ByteArray, replace: Boolean): Int {
        val expected = generation.get()
        if (bytes.size > UserLexiconFormat.MAX_IMPORT_BYTES) {
            throw UserDictionaryException(UserDictionaryFailure.IMPORT_TOO_LARGE)
        }
        val imported = UserLexiconFormat.parse(bytes)
        synchronized(lock) {
            ensureCurrent(expected)
            val target = if (replace) linkedMapOf() else loadTerms().associateByTo(linkedMapOf(), UserLexiconFormat::identity)
            for (candidate in imported) {
                val identity = UserLexiconFormat.identity(candidate)
                val existing = target[identity]
                if (existing == null && target.size >= MAX_TERMS) capacityExceeded()
                // Imported identifiers never alias a different local phrase or candidate route.
                target[identity] = candidate.copy(id = existing?.id ?: UUID.randomUUID().toString())
            }
            persist(target.values.toList(), expected)
        }
        return imported.size
    }

    private fun loadTerms(): List<UserTerm> {
        check(!deletionPending) { "User dictionary deletion is incomplete" }
        session.get()?.snapshot?.let { return it.terms }
        val bytes = store.read() ?: return emptyList()
        return try {
            UserLexiconFormat.parse(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private fun persist(values: List<UserTerm>, expected: Long, isCurrent: () -> Boolean = { true }) {
        check(!deletionPending) { "User dictionary deletion is incomplete" }
        ensureCurrent(expected)
        val bytes = UserLexiconFormat.serialize(values).toString().toByteArray(StandardCharsets.UTF_8)
        try {
            if (bytes.size > UserLexiconFormat.MAX_IMPORT_BYTES) capacityExceeded()
            ensureCurrent(expected)
            check(isCurrent())
            try {
                store.writeGuarded(bytes) {
                    if (expected != generation.get() || !isCurrent()) throw java.util.concurrent.CancellationException()
                }
            } catch (cancelled: java.util.concurrent.CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                writeFailure = UserDictionaryFailure.WRITE_FAILED
                writeFailureListeners.forEach { listener -> runCatching { listener(error) } }
                throw error
            }
            writeFailure = null
            persistedSize = bytes.size
        } finally {
            bytes.fill(0)
        }
        session.get()?.let { slot ->
            slot.snapshot = if (expected == generation.get()) buildIndexes(values) else null
        }
    }

    private fun ensureCurrent(expected: Long) {
        check(expected == generation.get()) { "User dictionary operation was cancelled" }
    }

    private fun findPhrase(terms: List<UserTerm>, shortcut: String, value: String, language: InputLanguage): Int =
        terms.indexOfFirst { it.shortcut.equals(shortcut, ignoreCase = true) && it.value == value && it.language == language }

    private fun isLearnable(value: String, minimum: Int, maximum: Int): Boolean =
        value.length in minimum..maximum && value.none(Char::isISOControl) && value.none(Char::isWhitespace) &&
            StandardCharsets.UTF_8.newEncoder().canEncode(value)

    private fun capacityExceeded(): Nothing = throw UserDictionaryException(UserDictionaryFailure.CAPACITY_EXCEEDED)

    private fun persistLearning(values: List<UserTerm>, expected: Long, removed: UserTerm?, added: UserTerm, isCurrent: () -> Boolean) {
        try {
            val previousSize = persistedSize
            if (previousSize != null) {
                val addedSize = UserLexiconFormat.serializedTermBytes(added)
                val removedSize = removed?.let(UserLexiconFormat::serializedTermBytes) ?: 0
                val separator = if (removed == null && values.size > 1) 1 else 0
                if (previousSize + addedSize - removedSize + separator > UserLexiconFormat.MAX_IMPORT_BYTES) capacityExceeded()
            }
            persist(values, expected, isCurrent)
        } catch (failure: UserDictionaryException) {
            if (failure.failure != UserDictionaryFailure.CAPACITY_EXCEEDED) throw failure
            if (persistedSize == null) {
                val bytes = UserLexiconFormat.serialize(loadTerms()).toString().toByteArray(StandardCharsets.UTF_8)
                try { persistedSize = bytes.size } finally { bytes.fill(0) }
            }
            if (writeFailure != failure.failure) {
                writeFailure = failure.failure
                writeFailureListeners.forEach { listener -> runCatching { listener(failure) } }
            }
        }
    }

    private fun indexes(): Indexes {
        check(!deletionPending)
        val slot = session.get()
        return slot?.snapshot ?: buildIndexes(loadTerms()).also { slot?.snapshot = it }
    }

    private fun buildIndexes(values: List<UserTerm>): Indexes {
        val snapshot = values.toList()
        val shortcuts = snapshot.groupBy { it.language }.mapValues { (_, languageTerms) ->
            languageTerms.map { IndexedTerm(it.shortcut.lowercase(Locale.ROOT), it) }.sortedBy { it.shortcut }
        }
        val frequencies = buildFrequencyLookup(snapshot)
        val byLanguage = snapshot.groupBy { it.language }.mapValues { (_, languageTerms) ->
            languageTerms.sortedWith(compareByDescending<UserTerm> { it.lastUsedEpochMillis }.thenBy { it.value })
        }
        val sorted = snapshot.sortedWith(compareByDescending<UserTerm> { it.lastUsedEpochMillis }.thenBy { it.value })
        return Indexes(snapshot, shortcuts, frequencies, byLanguage, sorted)
    }

    private fun buildFrequencyLookup(values: List<UserTerm>): PersonalFrequencyLookup {
        val frequencies = HashMap<InputLanguage, MutableMap<String, Int>>()
        values.forEach { term ->
            val byValue = frequencies.getOrPut(term.language) { HashMap() }
            val key = frequencyKey(term.value, term.language)
            byValue.merge(key, term.frequency) { total, frequency ->
                (total.toLong() + frequency).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            }
        }
        val snapshot = frequencies.mapValues { (_, byValue) -> byValue.toMap() }
        return PersonalFrequencyLookup { words, language ->
            val byValue = snapshot[language].orEmpty()
            val result = HashMap<String, Int>(words.size.coerceAtMost(PersonalFrequencyStore.MAX_LOOKUP))
            words.asSequence().map(String::trim).filter(String::isNotEmpty)
                .distinct().take(PersonalFrequencyStore.MAX_LOOKUP).forEach { word ->
                    byValue[frequencyKey(word, language)]?.let { result[word] = it }
                }
            result
        }
    }

    private fun frequencyKey(value: String, language: InputLanguage): String =
        if (language == InputLanguage.ENGLISH) value.lowercase(Locale.ROOT) else value

    private fun firstShortcutAtLeast(index: List<IndexedTerm>, prefix: String): Int {
        var low = 0
        var high = index.size
        while (low < high) {
            val middle = (low + high) / 2
            if (index[middle].shortcut < prefix) low = middle + 1 else high = middle
        }
        return low
    }

    private data class IndexedTerm(val shortcut: String, val term: UserTerm)

    private companion object {
        const val MAX_SUGGESTION_LIMIT = 50
        val termRank = compareByDescending<UserTerm> { it.frequency }
            .thenByDescending { it.lastUsedEpochMillis }.thenBy { it.id }
        val EXPORT_ASSOCIATED_DATA = "zeroinput:user-lexicon-export:v1".toByteArray(StandardCharsets.UTF_8)
    }
}
