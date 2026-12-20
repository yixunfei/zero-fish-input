package dev.zeroinput.ime.ai

import dev.zeroinput.ai.api.AiLimits
import dev.zeroinput.ai.api.AiStreamEvent

/** One pending UI callback, bounded text and terminal-event deduplication. */
internal class AiStreamDelivery(
    private val post: (() -> Unit) -> Boolean,
    private val deliver: (AiStreamEvent) -> Unit,
) : AutoCloseable {
    private val lock = Any()
    private val delta = StringBuilder()
    private val thinking = StringBuilder()
    private var receivedText = 0
    private var receivedThinking = 0
    private var terminal: AiStreamEvent? = null
    private var localGenerating = false
    private var posted = false
    private var ended = false
    private var closed = false

    fun offer(event: AiStreamEvent) {
        val schedule = synchronized(lock) {
            if (closed || ended) return
            when (event) {
                AiStreamEvent.Started -> return
                AiStreamEvent.LocalGenerating -> localGenerating = true
                is AiStreamEvent.Delta -> {
                    if (event.text.length > AiLimits.MAX_OUTPUT_CHARS - receivedText ||
                        event.thinking.length > AiLimits.MAX_OUTPUT_CHARS - receivedThinking) {
                        terminal = AiStreamEvent.Failed(dev.zeroinput.ai.api.AiProviderError.Response("AI output exceeded limit"))
                        ended = true
                    } else {
                        receivedText += event.text.length
                        receivedThinking += event.thinking.length
                        delta.append(event.text)
                        thinking.append(event.thinking)
                    }
                }
                else -> { terminal = event; ended = true }
            }
            if (posted) false else { posted = true; true }
        }
        if (schedule) {
            val posted = try {
                post(::drain)
            } catch (error: Error) {
                close()
                throw error
            } catch (_: Exception) {
                false
            }
            if (!posted) close()
        }
    }

    private fun drain() {
        val events = synchronized(lock) {
            posted = false
            if (closed) return
            buildList {
                if (localGenerating && terminal == null) add(AiStreamEvent.LocalGenerating)
                localGenerating = false
                if (delta.isNotEmpty() || thinking.isNotEmpty()) add(AiStreamEvent.Delta(delta.toString(), thinking.toString()))
                terminal?.let(::add)
            }.also { delta.setLength(0); thinking.setLength(0); terminal = null }
        }
        for (event in events) {
            if (synchronized(lock) { closed }) return
            try {
                deliver(event)
            } catch (error: Throwable) {
                close()
                if (error !is Exception) throw error
                return
            }
        }
    }

    override fun close() = synchronized(lock) {
        closed = true
        delta.setLength(0)
        thinking.setLength(0)
        terminal = null
    }
}
