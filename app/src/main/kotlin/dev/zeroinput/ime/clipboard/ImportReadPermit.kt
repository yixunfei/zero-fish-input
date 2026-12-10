package dev.zeroinput.ime.clipboard

import java.util.concurrent.atomic.AtomicBoolean

internal class ImportReadPermit(private val now: () -> Long, private val eligible: () -> Boolean) {
    val deadline = now() + 5_000L
    private val consumed = AtomicBoolean()

    fun current() = now() < deadline && eligible()
    fun acquire(source: () -> VaultImportSample?): VaultImportSample? {
        if (!consumed.compareAndSet(false, true) || !current()) return null
        val sample = try { source() } catch (_: RuntimeException) { null } ?: return null
        if (current()) return sample
        sample.close()
        return null
    }
}

internal class VaultImportSample(val text: CharArray, val timestamp: Long?) : AutoCloseable {
    override fun close() = text.fill('\u0000')
}
