package dev.zeroinput.ime.ai

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.zeroinput.ai.api.AiAttachment
import dev.zeroinput.ai.api.AiLimits

/** One expiring handoff, claimed only by an explicit tap in an eligible keyboard session. */
internal class AiContentInbox(
    private val schedule: (Long, Runnable) -> AutoCloseable? = { delay, action ->
        val handler = Handler(Looper.getMainLooper())
        if (handler.postDelayed(action, delay)) AutoCloseable { handler.removeCallbacks(action) } else null
    },
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private var pending: AiImportedContent? = null
    private var expiresAt = 0L
    private var timer: AutoCloseable? = null
    private var revision = 0L

    enum class PutResult { READY, INVALID_TEXT, UNAVAILABLE }

    /** Only INVALID_TEXT leaves the attachments with the caller for correction and retry. */
    @Synchronized fun put(content: AiImportedContent): PutResult {
        try {
            importedReferences(String(content.text))
        } catch (_: IllegalArgumentException) {
            content.text.fill('\u0000')
            return PutResult.INVALID_TEXT
        }
        // Keep the previous batch and its deadline until the new one can expire independently.
        val token = revision + 1
        val deadline = now() + LIFETIME_MS
        val nextTimer = schedule(LIFETIME_MS, Runnable { expireTransfer(token) })
        if (nextTimer == null) {
            content.close()
            return PutResult.UNAVAILABLE
        }
        clear()
        pending = content
        expiresAt = deadline
        timer = nextTimer
        return PutResult.READY
    }

    @Synchronized private fun expireTransfer(token: Long) {
        if (token == revision) clear()
    }

    @Synchronized fun available(): Boolean {
        expire()
        return pending != null
    }

    @Synchronized fun take(): AiImportedContent? {
        expire()
        return release()
    }

    /** Rejection retains ownership and the original deadline; acceptance transfers ownership. */
    @Synchronized fun claimIfAccepted(accept: (AiImportedContent) -> Boolean): Boolean? {
        expire()
        val content = pending ?: return null
        if (!accept(content)) return false
        release()
        return true
    }

    private fun expire() {
        if (pending != null && now() >= expiresAt) clear()
    }

    @Synchronized fun clear() {
        release()?.close()
    }

    private fun release(): AiImportedContent? {
        revision++
        timer?.close()
        timer = null
        return pending.also { pending = null }
    }

    companion object { const val LIFETIME_MS = 120_000L }
}

internal class AiImportedContent(val text: CharArray, val attachments: List<AiAttachment>) : AutoCloseable {
    init {
        require(text.size <= AiLimits.MAX_INPUT_CHARS)
        require(attachments.size <= AiLimits.MAX_ATTACHMENTS)
        require(attachments.sumOf { it.bytes.size } <= AiLimits.MAX_ATTACHMENT_BYTES)
    }

    override fun close() {
        text.fill('\u0000')
        attachments.forEach { it.bytes.fill(0) }
    }
    override fun toString() = "AiImportedContent(redacted)"
}
