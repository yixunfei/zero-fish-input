package dev.zeroinput.engine.api

data class PersonalSuggestion(
    val id: String,
    val text: String,
    val frequency: Int,
    val input: String = "",
    /** Match against this query in its active layout. The learning code remains in input. */
    val exactMatch: Boolean? = null,
)

interface PersonalizationStore {
    fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int): List<PersonalSuggestion>

    fun learn(
        shortcut: String,
        value: String,
        language: InputLanguage,
        learningAllowed: Boolean,
    )

    fun recordUse(id: String, learningAllowed: Boolean)

    fun learnIfCurrent(shortcut: String, value: String, language: InputLanguage, current: () -> Boolean) {
        if (current()) learn(shortcut, value, language, learningAllowed = true)
    }

    fun recordUseIfCurrent(id: String, current: () -> Boolean) {
        if (current()) recordUse(id, learningAllowed = true)
    }

    /** Prepares an edit's learning without writing. Queued stores bind the current deletion generation here. */
    fun prepareLearning(shortcut: String, value: String, language: InputLanguage): () -> Unit =
        { learn(shortcut, value, language, learningAllowed = true) }

    fun prepareUsageRecord(id: String): () -> Unit = { recordUse(id, learningAllowed = true) }

    /**
     * Invalidates writes that were accepted before the current privacy
     * policy became stricter.  Implementations that do not queue work may
     * keep the default no-op behavior.
     */
    fun invalidatePendingWrites() = Unit

    /**
     * Requests deletion of all personal entries. Asynchronous implementations
     * may return after acceptance, which is not proof of durable completion.
     * They throw if the request cannot be accepted (for example worker rejection
     * or closure), and keep stale data unavailable until an explicit retry succeeds.
     * User-visible completion must use the implementation's durable worker API.
     */
    fun clear() = Unit

    /**
     * Observes content readiness or revision changes without exposing the
     * underlying data.  Callbacks may arrive on a worker thread and must be
     * dispatched by the platform adapter before touching UI or session state.
     */
    fun observeChanges(listener: () -> Unit): AutoCloseable = AutoCloseable { }
}
