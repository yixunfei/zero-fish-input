package dev.zeroinput.ime.ai.workflow

import dev.zeroinput.ime.ai.AiDataGeneration
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkflowAuthorizationTest {
    @Test fun bindsEachApprovalToOneOwnerVersionEffectDocumentAndPayload() {
        val data = AiDataGeneration()
        val foreground = AtomicBoolean(true)
        val lease = WorkflowLease(data, foreground) { 0L }
        val key = WorkflowEffectKey(lease, WorkflowEffect.WRITE, "program-a", "fixture/one", "result-a")
        val approval = WorkflowApproval(key)
        assertFalse(approval.consume(key.copy(effect = WorkflowEffect.READ)))
        assertFalse(approval.consume(key.copy(templateVersion = "program-b")))
        assertFalse(approval.consume(key.copy(document = "fixture/two")))
        assertFalse(approval.consume(key.copy(payloadDigest = "result-b")))
        assertFalse(approval.consume(key.copy(lease = WorkflowLease(data, foreground) { 0L })))
        assertTrue(approval.consume(key))
        assertFalse(approval.consume(key))
    }

    @Test fun foregroundRevocationGenerationAndExpiryLoseConsent() {
        val data = AiDataGeneration()
        val foreground = AtomicBoolean(true)
        var tick = 100L
        val lease = WorkflowLease(data, foreground) { tick }
        val key = WorkflowEffectKey(lease, WorkflowEffect.READ, "program", "fixture/input")
        val approval = WorkflowApproval(key)
        foreground.set(false)
        assertFalse(approval.consume(key))
        foreground.set(true)
        tick = lease.deadline
        assertFalse(approval.consume(key))
        tick = 100L
        data.invalidate()
        assertFalse(approval.consume(key))
        val next = WorkflowLease(data, foreground) { tick }
        val revoked = key.copy(lease = next)
        next.revoke()
        assertFalse(WorkflowApproval(revoked).consume(revoked))
    }
}
