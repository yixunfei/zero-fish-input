package dev.zeroinput.ime.clipboard

import android.os.SystemClock

/** Owns one transient draft. No callback or Android component is retained here. */
internal class ClipboardImportRequest(private val text: CharArray, val allowsAiImport: Boolean = false,
                                    val allowsStegoImport: Boolean = false,
                                    private val now: () -> Long = SystemClock::elapsedRealtime) : AutoCloseable {
    enum class Phase { REVIEW, AUTHENTICATING, AUTHORIZED, SAVING, CLOSED }

    val length = text.size
    private var deadline = now() + 120_000L

    @Volatile
    var phase = Phase.REVIEW
        private set

    @Synchronized
    fun beginAuthentication(): Boolean {
        if (!transition(Phase.REVIEW, Phase.AUTHENTICATING)) return false
        deadline = now() + 30_000L
        return true
    }

    @Synchronized
    fun remainingMillis(): Long = (deadline - now()).coerceAtLeast(0L)

    @Synchronized
    fun authorize(grantDeadline: Long = Long.MAX_VALUE): Boolean {
        if (!transition(Phase.AUTHENTICATING, Phase.AUTHORIZED)) return false
        deadline = minOf(now() + 30_000L, grantDeadline)
        return current() == Phase.AUTHORIZED
    }

    @Synchronized
    fun beginSave(): Boolean = transition(Phase.AUTHORIZED, Phase.SAVING)

    /** Returned text is an immutable JVM copy whose lifetime is controlled by the caller. */
    @Synchronized
    fun copyText(): String? = when (current()) {
        Phase.AUTHORIZED, Phase.SAVING -> String(text)
        else -> null
    }

    @Synchronized
    fun copyChars(): CharArray? = when (current()) {
        Phase.AUTHORIZED, Phase.SAVING -> text.copyOf()
        else -> null
    }

    /** Copies the user-selected share text for the separate AI context confirmation. */
    @Synchronized
    fun copyForAi(): String? = if (allowsAiImport && current() == Phase.REVIEW) String(text) else null

    @Synchronized fun isSaving(): Boolean = current() == Phase.SAVING

    /** Consumes input for the local-only decrypt branch; it can no longer be forwarded to AI. */
    @Synchronized fun takeForStego(): CharArray? {
        if (!allowsStegoImport || current() != Phase.REVIEW) return null
        return text.copyOf().also { close() }
    }

    @Synchronized
    override fun close() {
        phase = Phase.CLOSED
        text.fill('\u0000')
    }

    private fun current(): Phase {
        if (phase != Phase.CLOSED && now() >= deadline) close()
        return phase
    }

    private fun transition(expected: Phase, next: Phase): Boolean {
        if (current() != expected) return false
        phase = next
        return true
    }
}
