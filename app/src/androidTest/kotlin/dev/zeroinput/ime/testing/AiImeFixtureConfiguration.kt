package dev.zeroinput.ime.testing

import dev.zeroinput.ime.AppGraph
import dev.zeroinput.userdata.AiConfiguration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Fixture changes revoke active sessions and can clear history. Never use a populated installation. */
internal class AiImeFixtureConfiguration(private val graph: AppGraph) : AutoCloseable {
    private val original = graph.aiConfiguration.read()

    init {
        check(original == AiConfiguration(enabled = original.enabled) && !graph.aiContentInbox.available()) {
            "Use a disposable installation with no saved AI settings or pending import"
        }
    }

    fun setEnabled(enabled: Boolean) = write(AiConfiguration(enabled = enabled, networkAllowed = false))

    override fun close() = write(original)

    private fun write(value: AiConfiguration) {
        val completed = CountDownLatch(1)
        var success = false
        graph.updateAiConfiguration(value) { success = it; completed.countDown() }
        check(completed.await(10, TimeUnit.SECONDS) && success)
    }
}
