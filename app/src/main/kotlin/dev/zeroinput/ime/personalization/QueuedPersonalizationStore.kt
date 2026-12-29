package dev.zeroinput.ime.personalization

import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.PersonalFrequencyLookup
import dev.zeroinput.engine.api.PersonalFrequencyStore
import dev.zeroinput.engine.api.PersonalSuggestion
import dev.zeroinput.engine.api.PersonalizationStore
import dev.zeroinput.engine.api.PagedPersonalizationStore
import dev.zeroinput.engine.api.PersonalSuggestionPage
import dev.zeroinput.ime.concurrency.recoverable
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.userdata.DictionaryEdits
import java.util.IdentityHashMap
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutorService
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal class QueuedPersonalizationStore(
    private val delegate: PersonalizationStore,
    private val preload: (() -> Boolean) -> Unit,
    private val executor: ExecutorService = BoundedExecutors.singleThread(
        name = "zeroinput-personalization",
        queueCapacity = MAX_PENDING_OPERATIONS,
    ),
) : PagedPersonalizationStore, PersonalFrequencyStore, AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val generation = AtomicLong(0L)
    private val dataRevision = AtomicLong(0L)
    private val viewRevision = AtomicLong(0L)
    @Volatile private var minimumSelectableRevision = 0L
    private val frequencyRevision = AtomicLong(0L)
    private val preparationRevision = AtomicLong(0L)
    private val clearRevision = AtomicLong(0L)
    @Volatile
    private var ready = false
    @Volatile
    private var clearBlocked = false
    private val stateLock = Any()
    private val submissionLock = Any()
    private val delegateLock = Any()
    private val changeListeners = CopyOnWriteArrayList<() -> Unit>()
    private val suggestionCache = object : LinkedHashMap<QueryKey, PersonalSuggestionPage>(
        MAX_CACHED_QUERIES,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<QueryKey, PersonalSuggestionPage>?,
        ): Boolean = size > MAX_CACHED_QUERIES
    }
    private val pendingQueries = HashMap<QueryKey, QueryStamp>()
    @Volatile private var frequencyLookup: PersonalFrequencyLookup? = null
    private var preloadGeneration: PreloadStamp? = null

    override fun suggestionsFor(
        prefix: String,
        language: InputLanguage,
        limit: Int,
    ): List<PersonalSuggestion> = suggestionPage(prefix, language, 0, limit).items

    override fun observeChanges(listener: () -> Unit): AutoCloseable {
        if (closed.get()) return AutoCloseable { }
        changeListeners += listener
        return AutoCloseable { changeListeners -= listener }
    }

    override fun suggestionPage(prefix: String, language: InputLanguage, offset: Int, limit: Int): PersonalSuggestionPage {
        require(limit in 0..MAX_SUGGESTION_LIMIT)
        require(offset in 0..20000)
        val normalized = prefix.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty() || limit == 0 || closed.get()) return PersonalSuggestionPage(revision = viewRevision.get())

        schedulePreload()
        // Unavailable/cleared data must erase the display immediately. Only a
        // cache miss within the same ready revision may preserve a visible page.
        if (!ready || clearBlocked) return unavailablePage(language)

        val key = QueryKey(normalized, language, offset)
        val (cached, revision) = synchronized(stateLock) { suggestionCache[key] to viewRevision.get() }
        if (cached != null) {
            val page = cached.copy(items = cached.items.take(limit),
                hasMore = cached.hasMore || cached.items.size > limit, revision = revision)
            // Management can revoke the page while we copy rows outside the lock.
            return if (canSelectSuggestion(revision)) page else unavailablePage(language)
        }

        // A cache miss is deliberately non-blocking. The delegate may still
        // touch encrypted storage or sort a large dictionary, so never call
        // it from the IME key path.
        scheduleSuggestionQuery(key, dataRevision.get())
        return unavailablePage(language, revision)
    }

    override fun canSelectSuggestion(revision: Long): Boolean =
        !closed.get() && !clearBlocked && ready && revision >= minimumSelectableRevision

    private fun unavailablePage(language: InputLanguage, queryRevision: Long? = null): PersonalSuggestionPage {
        val pending = queryRevision?.takeIf(::canSelectSuggestion)
        val current = pending ?: viewRevision.get()
        return if (language == InputLanguage.CHINESE && delegate is DictionaryPersonalizationStore)
            delegate.pendingPage(current, usePreparedFilters = pending != null)
        else PersonalSuggestionPage(ready = pending == null, revision = current)
    }

    /**
     * Answers from the prepared frequency snapshot only. A cold snapshot
     * returns no frequencies for this call, preserving editorial order.
     */
    override fun frequenciesFor(words: List<String>, language: InputLanguage): Map<String, Int> {
        val operationGeneration = generation.get()
        val revision = frequencyRevision.get()
        if (closed.get() || clearBlocked) return emptyMap()
        val wanted = words.asSequence().map(String::trim).filter(String::isNotEmpty)
            .distinct().take(PersonalFrequencyStore.MAX_LOOKUP).toList()
        if (wanted.isEmpty()) return emptyMap()
        schedulePreload()
        if (!ready) return emptyMap()
        val snapshot = frequencyLookup ?: return emptyMap()
        val result = recoverable { snapshot.frequenciesFor(wanted, language) }
            .getOrDefault(emptyMap())
            .filter { (word, frequency) -> word in wanted && frequency > 0 }
        // A newly prepared mirror may already be ready, even with the same lookup object.
        return if (isGenerationCurrent(operationGeneration) && ready && frequencyRevision.get() == revision)
            result else emptyMap()
    }

    /**
     * Prepares the exact-value frequency index on the existing worker without
     * publishing a UI result.
     */
    fun warmFrequencyLookup() {
        schedulePreload()
    }

    override fun learn(
        shortcut: String,
        value: String,
        language: InputLanguage,
        learningAllowed: Boolean,
    ) {
        if (learningAllowed) prepareLearning(shortcut, value, language).invoke()
    }

    override fun recordUse(id: String, learningAllowed: Boolean) {
        if (learningAllowed) prepareUsageRecord(id).invoke()
    }

    override fun prepareLearning(shortcut: String, value: String, language: InputLanguage): () -> Unit =
        prepareWrite { current -> delegate.learnIfCurrent(shortcut, value, language, current) }

    override fun prepareUsageRecord(id: String): () -> Unit =
        prepareWrite { current -> delegate.recordUseIfCurrent(id, current) }

    private fun prepareWrite(write: (() -> Boolean) -> Unit): () -> Unit {
        val operationGeneration = generation.get()
        if (!isGenerationCurrent(operationGeneration)) return {}
        return { enqueueWrite(operationGeneration, write) }
    }

    private fun enqueueWrite(operationGeneration: Long, write: (() -> Boolean) -> Unit) {
        if (!isGenerationCurrent(operationGeneration)) return
        val operationFrequencyRevision = frequencyRevision.get()
        schedulePreload()
        // A query waiting behind the write may retain an old pending marker.
        // Its generation checks still prevent stale publication after this reset.
        invalidateSuggestionCache()
        enqueue {
            if (!isGenerationCurrent(operationGeneration)) return@enqueue
            val result = recoverable {
                withDelegate {
                    if (!isGenerationCurrent(operationGeneration)) return@enqueue
                    try {
                        write { isGenerationCurrent(operationGeneration) }
                    } catch (cancelled: CancellationException) {
                        // The final storage guard can observe revocation during a write.
                        // Only the queue's own obsolete operation ends here.
                        if (isGenerationCurrent(operationGeneration)) throw cancelled
                        return@enqueue
                    }
                    if (!isGenerationCurrent(operationGeneration)) return@enqueue
                    (delegate as? PersonalFrequencyStore)?.frequencyLookupSnapshot()
                }
            }
            result.onSuccess { snapshot ->
                if (!isGenerationCurrent(operationGeneration)) return@onSuccess
                publishFrequencyLookup(operationGeneration, operationFrequencyRevision, snapshot)
                dataRevision.incrementAndGet()
                invalidateSuggestionCache()
            }
        }
    }

    override fun invalidatePendingWrites() {
        // A settings/privacy change can happen while a learn or usage update
        // is waiting in the executor.  Advance the same generation used by
        // clear() so that operation is discarded before it reaches the
        // encrypted delegate.
        generation.incrementAndGet()
        synchronized(submissionLock) {
            // Privacy/session revocation drops queued optional work before it
            // consumes executor capacity. An in-flight task checks its token
            // again after acquiring the delegate lock.
            cancelQueuedOptionalWork()
        }
        synchronized(stateLock) {
            pendingQueries.clear()
            preloadGeneration = null
        }
        invalidatePreparedData()
    }

    /** Invalidates prepared reads without discarding already authorized learning writes. */
    fun invalidatePreparedData() {
        preparationRevision.incrementAndGet()
        invalidateFrequencyLookup()
        (delegate as? DictionaryPersonalizationStore)?.invalidate()
        ready = false
        dataRevision.incrementAndGet()
        invalidateSuggestionCache(revokeSelections = true)
    }

    override fun clear() {
        enqueueClear(await = false)
    }

    /**
     * Clears the encrypted delegate and waits for durable completion.  This
     * is intended for a settings worker, never for the IME input thread.
     * Calling code can therefore give the user an accurate completion signal
     * while normal key handling remains fully asynchronous.
     */
    fun clearAndAwait() {
        // Null means the rejected task already completed synchronously on this settings worker.
        val task = enqueueClear(await = true) ?: return
        try {
            task.get()
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            // Invalidate a task that is already running before stopping the
            // executor.  shutdownNow() only removes queued tasks; the extra
            // generation check keeps a running callback from publishing into
            // a destroyed store.
            generation.incrementAndGet()
            invalidateFrequencyLookup()
            ready = false
            synchronized(stateLock) {
                suggestionCache.clear()
                pendingQueries.clear()
                preloadGeneration = null
            }
            (delegate as? DictionaryPersonalizationStore)?.invalidate()
            // shutdownNow drains queued futures without completing their waiters.
            executor.shutdownNow().filterIsInstance<AwaitableControlTask>().forEach { it.cancel(false) }
            changeListeners.clear()
            BoundedExecutors.purge(executor)
        }
    }

    private fun enqueue(operation: () -> Unit): Boolean {
        return synchronized(submissionLock) {
            if (closed.get()) return@synchronized false
            try {
                executor.execute(OptionalTask(operation))
                true
            } catch (_: RejectedExecutionException) {
                // A bounded queue can reject optional learning during a burst;
                // callers keep the input path usable and a later interaction can
                // retry preload instead of leaving the store permanently stuck.
                false
            }
        }
    }

    private fun cancelQueuedOptionalWork() {
        BoundedExecutors.cancelQueued(executor) { task -> task is OptionalTask }
    }

    private fun enqueueClear(await: Boolean): java.util.concurrent.Future<*>? {
        if (closed.get()) {
            error("Personalization store is closed")
        }
        generation.incrementAndGet()
        val clearPreparationRevision = preparationRevision.incrementAndGet()
        val clearFrequencyRevision = invalidateFrequencyLookup()
        val clearAttempt = clearRevision.incrementAndGet()
        ready = false
        clearBlocked = true
        (delegate as? DictionaryPersonalizationStore)?.invalidate()
        // Hide the old in-memory view immediately.  The encrypted delegate is
        // cleared on the worker, but callers must not continue seeing stale
        // personal candidates during that interval.
        invalidateSuggestionCache(revokeSelections = true)
        // A clear operation also serves as the initialization barrier when
        // no preload has been requested yet.  This prevents a later key event
        // from scheduling a preload that could re-expose data before clearing.
        val clearGeneration = generation.get()
        val clearStamp = PreloadStamp(clearGeneration, clearPreparationRevision)
        synchronized(stateLock) {
            preloadGeneration = clearStamp
        }
        fun performClear(propagateFailure: Boolean) {
            if (closed.get()) {
                if (propagateFailure) throw CancellationException()
                return
            }
            // If clearing fails, keeping the store unavailable is safer
            // than exposing data that the user asked us to remove.
            val clearResult = recoverable {
                withDelegate {
                    delegate.clear()
                    (delegate as? PersonalFrequencyStore)?.frequencyLookupSnapshot()
                }
            }
            clearResult
                .onSuccess {
                    val snapshot = it
                    dataRevision.incrementAndGet()
                    if (clearAttempt == clearRevision.get()) clearBlocked = false
                    synchronized(stateLock) {
                        if (preloadGeneration == clearStamp) preloadGeneration = null
                        suggestionCache.clear()
                        if (clearFrequencyRevision == frequencyRevision.get() &&
                            clearGeneration == generation.get() &&
                            clearPreparationRevision == preparationRevision.get() && !closed.get()) {
                            frequencyLookup = snapshot
                        }
                    }
                    if (clearGeneration == generation.get() &&
                        clearPreparationRevision == preparationRevision.get() && !closed.get()) ready = true
                }
                .onFailure {
                    synchronized(stateLock) {
                        if (preloadGeneration == clearStamp) clearBlocked = true
                    }
                    ready = false
                }
            if (propagateFailure) clearResult.getOrThrow()
        }
        var runSynchronously = false
        val task = synchronized(submissionLock) {
            // Learning and query work is optional; a user-requested clear is
            // a control operation and must not wait behind stale queued work.
            // Any task already running is generation-invalidated and is also
            // serialized with clear by delegateLock below.
            cancelQueuedOptionalWork()
            try {
                if (await) {
                    val clearTask = AwaitableControlTask { performClear(true) }
                    executor.execute(clearTask)
                    clearTask
                } else {
                    executor.execute(ControlTask { performClear(false) })
                    null
                }
            } catch (error: RejectedExecutionException) {
                if (await) {
                    // This is only the durable settings path. The caller is
                    // already on a worker, so a final synchronous attempt is
                    // preferable to reporting success while old data remains.
                    runSynchronously = true
                    null
                } else {
                    synchronized(stateLock) {
                        if (preloadGeneration == clearStamp) clearBlocked = true
                    }
                    // Never run storage on the IME caller or report an unperformed
                    // deletion as accepted. An explicit retry can enqueue it again.
                    throw error
                }
            }
        }
        if (runSynchronously) {
            performClear(true)
        }
        return task
    }

    private fun schedulePreload() {
        if (ready || clearBlocked || closed.get()) return
        val stamp = PreloadStamp(generation.get(), preparationRevision.get())
        synchronized(stateLock) {
            if (closed.get() || ready) return
            if (preloadGeneration == stamp) return
            preloadGeneration = stamp
        }
        if (!enqueue {
            if (!isPreparationCurrent(stamp)) {
                synchronized(stateLock) {
                    if (preloadGeneration == stamp) preloadGeneration = null
                }
                return@enqueue
            }
            try {
                val preparedFrequencyRevision = frequencyRevision.get()
                val result = recoverable {
                    withDelegate {
                        if (isPreparationCurrent(stamp)) {
                            preload { isPreparationCurrent(stamp) }
                            if (isPreparationCurrent(stamp))
                                (delegate as? PersonalFrequencyStore)?.frequencyLookupSnapshot() else null
                        } else {
                            null
                        }
                    }
                }
                synchronized(stateLock) {
                    if (preloadGeneration == stamp) {
                        preloadGeneration = null
                    }
                    if (isPreparationCurrent(stamp) && result.isSuccess) {
                        suggestionCache.clear()
                        if (preparedFrequencyRevision == frequencyRevision.get()) frequencyLookup = result.getOrNull()
                        ready = true
                    } else if (isPreparationCurrent(stamp)) {
                        ready = false
                    }
                }
                if (isPreparationCurrent(stamp) && result.isSuccess) notifyChanges()
            } finally {
                synchronized(stateLock) {
                    if (preloadGeneration == stamp) preloadGeneration = null
                }
            }
        }) {
            synchronized(stateLock) {
                if (preloadGeneration == stamp) {
                    preloadGeneration = null
                }
            }
        }
    }

    private fun scheduleSuggestionQuery(key: QueryKey, queryRevision: Long) {
        val queryGeneration = generation.get()
        val queryStamp = QueryStamp(queryGeneration, queryRevision)
        synchronized(stateLock) {
            if (!isQueryCurrent(queryGeneration, queryRevision) || suggestionCache.containsKey(key)) return
            if (pendingQueries[key] == queryStamp) return
            pendingQueries[key] = queryStamp
        }
        if (!enqueue {
                try {
                    if (isQueryCurrent(queryGeneration, queryRevision)) {
                        val values = recoverable {
                            withDelegate {
                                if (isQueryCurrent(queryGeneration, queryRevision)) {
                                    (delegate as? PagedPersonalizationStore)?.suggestionPage(
                                        key.prefix, key.language, key.offset, MAX_SUGGESTION_LIMIT,
                                    ) ?: PersonalSuggestionPage(if (key.offset == 0) delegate.suggestionsFor(
                                        key.prefix,
                                        key.language,
                                        MAX_SUGGESTION_LIMIT,
                                    ) else emptyList())
                                } else {
                                    null
                                }
                            }
                        }.getOrNull()
                        var published = false
                        synchronized(stateLock) {
                            if (values != null && isQueryCurrent(queryGeneration, queryRevision)) {
                                published = cachePage(key, values)
                            }
                        }
                        if (published) notifyChanges()
                    }
                } finally {
                    synchronized(stateLock) {
                        if (pendingQueries[key] == queryStamp) pendingQueries.remove(key)
                    }
                }
            }) {
            synchronized(stateLock) {
                if (pendingQueries[key] == queryStamp) pendingQueries.remove(key)
            }
        }
    }

    /** Called on the worker under stateLock. Never hash the contents of a filter set here. */
    private fun cachePage(key: QueryKey, page: PersonalSuggestionPage): Boolean {
        val seen = IdentityHashMap<Set<String>, Boolean>()
        fun cost(keys: Set<String>): Long = if (seen.put(keys, true) == null) keys.size.toLong() else 0L
        var keys = 0L
        var canonical = 0L
        fun retain(value: PersonalSuggestionPage): Boolean {
            keys += cost(value.suppressedDictionaryTexts) + cost(value.suppressedDictionaryEntries)
            canonical += cost(value.suppressedCanonicalEntries)
            // Each legal edit contributes a text, a reading and at most one compact alias.
            // The exact reading index reuses those strings, with at most one reference per edit.
            return keys <= 3L * DictionaryEdits.MAX_ENTRIES && canonical <= DictionaryEdits.MAX_ENTRIES
        }
        if (!retain(page)) {
            // A malformed result must not trigger an endless miss/refresh cycle.
            suggestionCache[key] = PersonalSuggestionPage(ready = false, editsUnproven = true)
            return false
        }
        val older = suggestionCache.values.toList()
        val retained = older.asReversed().takeWhile(::retain).size
        val oldest = suggestionCache.keys.iterator()
        repeat(older.size - retained) { oldest.next(); oldest.remove() }
        suggestionCache[key] = page
        return suggestionCache.containsKey(key)
    }

    private fun isQueryCurrent(queryGeneration: Long, queryRevision: Long): Boolean =
        !closed.get() && ready &&
            queryGeneration == generation.get() && queryRevision == dataRevision.get()

    private fun invalidateFrequencyLookup(): Long = synchronized(stateLock) {
        frequencyLookup = null
        frequencyRevision.incrementAndGet()
    }

    private fun publishFrequencyLookup(
        operationGeneration: Long,
        expectedRevision: Long,
        snapshot: PersonalFrequencyLookup?,
    ) {
        synchronized(stateLock) {
            if (isGenerationCurrent(operationGeneration) && frequencyRevision.get() == expectedRevision) {
                frequencyLookup = snapshot
            }
        }
    }

    private fun isGenerationCurrent(operationGeneration: Long): Boolean =
        !closed.get() && !clearBlocked && operationGeneration == generation.get()

    private fun isPreparationCurrent(stamp: PreloadStamp): Boolean =
        !closed.get() && stamp.generation == generation.get() &&
            stamp.revision == preparationRevision.get()

    private inline fun <T> withDelegate(block: () -> T): T = synchronized(delegateLock) { block() }

    private fun invalidateSuggestionCache(revokeSelections: Boolean = false) {
        synchronized(stateLock) {
            val revision = viewRevision.incrementAndGet()
            // Learning reorders rows without changing their identity. Management edits and
            // clearing also revoke taps on previously published pages, even after preload.
            if (revokeSelections) minimumSelectableRevision = revision
            suggestionCache.clear()
            pendingQueries.clear()
        }
        notifyChanges()
    }

    private fun notifyChanges() {
        if (closed.get()) return
        changeListeners.forEach { listener -> recoverable { listener() } }
    }

    private data class QueryKey(
        val prefix: String,
        val language: InputLanguage,
        val offset: Int,
    )

    private data class QueryStamp(
        val generation: Long,
        val revision: Long,
    )

    private data class PreloadStamp(
        val generation: Long,
        val revision: Long,
    )

    private class OptionalTask(private val operation: () -> Unit) : Runnable {
        override fun run() = runContained(operation)
    }

    private class ControlTask(private val operation: () -> Unit) : Runnable {
        override fun run() = runContained(operation)
    }

    private class AwaitableControlTask(operation: () -> Unit) :
        FutureTask<Unit>(Callable { operation(); Unit })

    private companion object {
        const val MAX_PENDING_OPERATIONS = 64
        const val MAX_CACHED_QUERIES = 64
        const val MAX_SUGGESTION_LIMIT = 50
    }
}

// Worker Runnables are the outermost task boundary: storage or listener
// cancellation/failures must never escape to the thread's default handler.
private fun runContained(operation: () -> Unit) {
    try {
        operation()
    } catch (_: CancellationException) {
        // Task or storage generation cancellation is normal concurrency control.
    } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
    } catch (_: Exception) {
        // Degradation is handled by each branch's recoverable/onFailure logic.
    }
}
