package dev.zeroinput.program

import dev.zeroinput.program.LocalProgram.Error
import dev.zeroinput.program.LocalProgram.Input
import dev.zeroinput.program.LocalProgram.Outcome

internal const val MAX_DEPTH = 32
internal const val MAX_NODES = 256
internal const val MAX_COLLECTION_SIZE = 1_024
internal const val MAX_STEPS = 10_000
internal const val MAX_MEMORY = 1024 * 1024

internal class ProgramFailure(val outcome: Outcome.Failed) : RuntimeException(null, null, false, false)

internal fun fail(error: Error, input: Input? = null, offset: Int? = null): Nothing =
    throw ProgramFailure(Outcome.Failed(error, input, offset))

internal class ProgramBudget(
    private val acceptedAtNanos: Long,
    private val stopped: () -> Boolean,
    private val clock: () -> Long = System::nanoTime,
) {
    private var steps = 0
    private var bytes = 0

    fun checkpoint() {
        if (stopped()) fail(Error.STOPPED)
        if (clock() - acceptedAtNanos >= LocalProgram.TIMEOUT_MILLIS * 1_000_000) fail(Error.TIMEOUT)
    }

    fun work(cost: Int = 1) {
        checkpoint()
        if (cost > MAX_STEPS - steps) fail(Error.STEPS)
        steps += cost
    }

    fun allocate(cost: Int) {
        checkpoint()
        if (cost > MAX_MEMORY - bytes) fail(Error.MEMORY)
        bytes += cost
    }

    fun measure(text: String, maxBytes: Int, input: Input, offset: Int = 0) {
        if (text.length > maxBytes) fail(Error.INPUT_SIZE, input, offset)
        var size = 0
        var i = 0
        var nextCheckpoint = 0
        while (i < text.length) {
            if (i >= nextCheckpoint) {
                checkpoint()
                nextCheckpoint = i + 64
            }
            val ch = text[i++]
            size += when {
                ch.isHighSurrogate() -> {
                    if (i == text.length || !text[i].isLowSurrogate()) fail(Error.INVALID_UNICODE, input, offset + i - 1)
                    i++
                    4
                }
                ch.isLowSurrogate() -> fail(Error.INVALID_UNICODE, input, offset + i - 1)
                ch < '\u0080' -> 1
                ch < '\u0800' -> 2
                else -> 3
            }
            if (size > maxBytes) fail(Error.INPUT_SIZE, input, offset)
        }
    }
}
