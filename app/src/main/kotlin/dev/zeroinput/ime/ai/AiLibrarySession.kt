package dev.zeroinput.ime.ai

import java.util.concurrent.CancellationException
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicLong

/** No write was dispatched, or a fresh read confirms the original revision. */
internal class AiLibraryNotSaved : IllegalStateException()

/** Shared cancellation boundary for private library views, independent of their record schema. */
internal class AiLibrarySession<T>(
    private val executor: Executor,
    private val data: AiDataGeneration,
    private val post: (() -> Unit) -> Boolean,
    private val deliver: (Result<T>) -> Unit,
) : AutoCloseable {
    private val generation = AtomicLong()
    private val dataToken = data.current()
    @Volatile private var closed = false

    fun run(work: (() -> Boolean) -> T) = dispatch({ IllegalStateException("Library unavailable") }, work)

    /** Check an uncertain commit once on the same worker. A conflict never triggers a second write. */
    fun write(
        expectedRevision: Long,
        value: T,
        read: (() -> Boolean) -> T,
        write: (Long, T, () -> Boolean) -> T,
        revision: (T) -> Long,
        sameContent: (T, T) -> Boolean,
    ) = dispatch(::AiLibraryNotSaved) { current ->
        try {
            write(expectedRevision, value, current)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            check(current())
            val actual = read(current)
            when (revision(actual)) {
                expectedRevision -> throw AiLibraryNotSaved()
                expectedRevision + 1 -> actual.also { check(sameContent(it, value)) }
                else -> error("Library changed")
            }
        }
    }

    private fun dispatch(rejected: () -> Exception, work: (() -> Boolean) -> T) {
        val token = generation.incrementAndGet()
        val current = { !closed && generation.get() == token && data.isCurrent(dataToken) }
        if (!current()) return
        try {
            executor.execute {
                if (!current()) return@execute
                val result = runCatching { work(current) }
                post { if (current()) deliver(result) }
            }
        } catch (_: RejectedExecutionException) {
            if (current()) deliver(Result.failure(rejected()))
        }
    }

    override fun close() { closed = true; generation.incrementAndGet() }
}
