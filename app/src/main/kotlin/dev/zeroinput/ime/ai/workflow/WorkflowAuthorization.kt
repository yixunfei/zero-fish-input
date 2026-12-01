package dev.zeroinput.ime.ai.workflow

import android.os.CancellationSignal
import android.os.SystemClock
import dev.zeroinput.ime.ai.AiDataGeneration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal enum class WorkflowEffect { READ, WRITE }

internal class WorkflowLease(
    private val data: AiDataGeneration,
    private val foreground: AtomicBoolean,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val generation = data.current()
    private val revoked = AtomicBoolean()
    val deadline = clock() + 300_000L

    fun current() = !revoked.get() && data.isCurrent(generation) && clock() < deadline
    fun active() = current() && foreground.get()
    fun revoke() { revoked.set(true) }
}

internal data class WorkflowEffectKey(
    val lease: WorkflowLease,
    val effect: WorkflowEffect,
    val templateVersion: String,
    val document: String,
    val payloadDigest: String? = null,
)

internal class WorkflowApproval(private val binding: WorkflowEffectKey) {
    private val used = AtomicBoolean()

    fun consume(expected: WorkflowEffectKey): Boolean =
        binding == expected && binding.lease.active() && used.compareAndSet(false, true)
}

internal class WorkflowOperation(val lease: WorkflowLease) {
    val signal = CancellationSignal()
    private val writePhase = AtomicInteger(PENDING)
    private val deadline = SystemClock.elapsedRealtime() + 30_000L

    fun current() = lease.active() && !signal.isCanceled && SystemClock.elapsedRealtime() < deadline
    fun beginWrite() = current() && writePhase.compareAndSet(PENDING, DISPATCHED)
    val dispatched get() = writePhase.get() == DISPATCHED

    fun revokeBeforeWrite(): Boolean {
        writePhase.compareAndSet(PENDING, REVOKED)
        return dispatched
    }

    private companion object {
        const val PENDING = 0
        const val DISPATCHED = 1
        const val REVOKED = 2
    }
}
