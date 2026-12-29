package dev.zeroinput.ime.ai.device

import dev.zeroinput.ai.api.DeviceAgentPolicy
import dev.zeroinput.ai.api.DeviceAgentLimits
import dev.zeroinput.ai.api.DeviceCapabilityScope
import dev.zeroinput.ai.api.DeviceStage6Capability
import dev.zeroinput.ai.api.DeviceStage6Grant
import dev.zeroinput.ai.api.DeviceStage6Operation
import dev.zeroinput.ai.api.DeviceStage6OperationRequest
import dev.zeroinput.ai.api.DeviceStage6Result
import dev.zeroinput.ai.api.DeviceStage6ResultStatus
import dev.zeroinput.ai.api.AiAttachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

class DeviceStage6ControllerTest {
    @Test fun endingTaskRevokesImmediatelyAndHandsProviderCleanupOffOnlyOnce() {
        val cleanup = ArrayDeque<Runnable>()
        val bytes = byteArrayOf(4, 5)
        var closes = 0
        var deliveries = 0
        lateinit var controller: DeviceStage6Controller
        val platform = object : DeviceStage6Platform {
            override fun execute(request: DeviceStage6OperationRequest, maxAttachmentBytes: Int,
                stillValid: () -> Boolean, cancellation: DeviceStage6Cancellation): DeviceStage6Result {
                cancellation.register { closes++ }
                controller.endTask(request.taskId)
                controller.endTask(request.taskId)
                assertTrue(cancellation.isCancelled)
                assertFalse(stillValid())
                assertEquals(0, closes)
                return DeviceStage6Result(DeviceStage6ResultStatus.SUCCESS, "Late", AiAttachment("image/jpeg", bytes, "public.jpg"))
            }
        }
        controller = controller(Executor { it.run() }, platform, Executor { cleanup += it })
        val handle = controller.execute(policy, grant(), request(), "approval", true) { deliveries++ }
        handle.cancel()
        assertEquals(0, deliveries)
        assertTrue(bytes.all { it == 0.toByte() })
        cleanup.single().run()
        assertEquals(1, closes)
        controller.close()
    }

    @Test fun rejectingCleanupNeverRunsBlockingListenersInlineOrRestoresAccess() {
        var requests = 0
        val cancellation = DeviceStage6Cancellation { requests++; throw RejectedExecutionException() }
        var closes = 0
        cancellation.register { closes++ }
        cancellation.cancel()
        cancellation.cancel()
        assertEquals(1, requests)
        assertTrue(cancellation.isCancelled)
        assertEquals(0, closes)
        cancellation.register { closes++ }
        assertEquals(0, closes)
    }

    private val now = 2_000L
    private val target = dev.zeroinput.ai.api.DeviceStage6Target(DeviceStage6Capability.CONTACTS, "42")
    private val policy = DeviceAgentPolicy(
        enabled = true,
        disclosureAccepted = true,
        stage6DisclosureAccepted = true,
        stage6Capabilities = setOf(DeviceStage6Capability.CONTACTS),
        scope = DeviceCapabilityScope.FULL_SUPPORT,
    )

    @Test
    fun directOperationRequiresCurrentSingleUseApprovalAndExactTarget() {
        val platform = FakePlatform()
        val controller = controller(Executor { it.run() }, platform)
        val result = mutableListOf<DeviceStage6Result>()

        controller.execute(policy, grant(), request(), "approve-1", approved = true, deliver = result::add)
        controller.execute(policy, grant(), request(), "approve-1", approved = true, deliver = result::add)

        assertEquals(1, platform.calls)
        assertEquals(DeviceStage6ResultStatus.SUCCESS, result.first().status)
        assertEquals(DeviceStage6ResultStatus.REJECTED, result.last().status)
        controller.close()
    }

    @Test
    fun prefixedModelCallIdUpTo128CharactersIsAccepted() {
        val platform = FakePlatform()
        val controller = controller(Executor { it.run() }, platform)
        val result = mutableListOf<DeviceStage6Result>()
        val approvalId = "stage6-" + "a".repeat(128)

        controller.execute(policy, grant(), request(), approvalId, approved = true, deliver = result::add)

        assertEquals(1, platform.calls)
        assertEquals(DeviceStage6ResultStatus.SUCCESS, result.single().status)
        controller.close()
    }

    @Test
    fun queuedOperationIsDiscardedAfterTaskInvalidation() {
        var queued: Runnable? = null
        val platform = FakePlatform()
        val controller = controller(Executor { queued = it }, platform)
        val result = mutableListOf<DeviceStage6Result>()
        controller.execute(policy, grant(), request(), "approve-2", approved = true, deliver = result::add)

        controller.invalidate()
        requireNotNull(queued).run()

        assertEquals(0, platform.calls)
        assertTrue(result.isEmpty())
        controller.close()
    }

    @Test
    fun policyRejectsUnlistedTargetAndMissingApproval() {
        val evaluator = DeviceStage6PolicyEvaluator { now }
        val request = request()
        assertEquals(
            DeviceStage6PolicyReason.TARGET_NOT_ALLOWED,
            evaluator.check(policy, grant(targetId = "43"), request, true, "com.example.target", true).reason,
        )
        assertEquals(
            DeviceStage6PolicyReason.APPROVAL_REQUIRED,
            evaluator.check(policy, grant(), request, true, "com.example.target", false).reason,
        )
    }

    @Test fun lateWorkerCannotReleaseTheNextGenerationOfTheSameTask() {
        val queued = ArrayDeque<Runnable>()
        val platform = FakePlatform()
        val controller = controller(Executor { queued += it }, platform)
        val delivered = mutableListOf<DeviceStage6Result>()
        controller.execute(policy, grant(), request(), "first", true, deliver = delivered::add)
        controller.invalidate()
        val current = controller.currentGeneration
        controller.execute(policy, grant(generation = current), request(current), "second", true, deliver = delivered::add)
        queued.removeFirst().run()
        assertTrue(delivered.isEmpty())
        queued.removeFirst().run()
        assertEquals(1, platform.calls)
        assertEquals(DeviceStage6ResultStatus.SUCCESS, delivered.single().status)
        controller.close()
    }

    @Test
    fun policyRejectsGrantLongerThanOneMinute() {
        val longGrant = grant().let {
            DeviceStage6Grant(
                taskId = it.taskId,
                generation = it.generation,
                taskTargetPackage = it.taskTargetPackage,
                capability = it.capability,
                operations = it.operations,
                targets = it.targets,
                expiresAtElapsedMillis = now + DeviceAgentLimits.MAX_STAGE6_GRANT_MS + 1,
            )
        }
        assertEquals(
            DeviceStage6PolicyReason.GRANT_EXPIRED,
            DeviceStage6PolicyEvaluator { now }.check(policy, longGrant, request(), true, "com.example.target", true).reason,
        )
    }

    @Test
    fun notificationGrantAllowsNamedUserAppAndRejectsPlatformControls() {
        val notificationPolicy = policy.copy(stage6Capabilities = setOf(DeviceStage6Capability.NOTIFICATIONS))
        val evaluator = DeviceStage6PolicyEvaluator { now }
        val allowedTarget = dev.zeroinput.ai.api.DeviceStage6Target(
            DeviceStage6Capability.NOTIFICATIONS,
            "com.whatsapp",
            "com.whatsapp",
        )
        val allowedRequest = notificationRequest(allowedTarget)

        assertEquals(
            DeviceStage6PolicyReason.ALLOWED,
            evaluator.check(notificationPolicy, notificationGrant(allowedTarget), allowedRequest, true,
                "com.example.target", true).reason,
        )

        val blockedTarget = allowedTarget.copy(id = "com.android.permissioncontroller", packageName = "com.android.permissioncontroller")
        assertEquals(
            DeviceStage6PolicyReason.TARGET_NOT_ALLOWED,
            evaluator.check(notificationPolicy, notificationGrant(blockedTarget), notificationRequest(blockedTarget), true,
                "com.example.target", true).reason,
        )
    }

    @Test
    fun resultStringNeverContainsPrivatePayload() {
        val result = DeviceStage6Result(DeviceStage6ResultStatus.SUCCESS, "private contact content")
        assertFalse(result.toString().contains("private contact content"))
        assertTrue(result.toString().contains("redacted"))
    }

    @Test
    fun rejectedExecutorReleasesOperationSlotForAFreshApprovalInTheSameTask() {
        var reject = true
        val platform = FakePlatform()
        val executor = Executor {
            if (reject) throw RejectedExecutionException()
            it.run()
        }
        val controller = controller(executor, platform)
        val results = mutableListOf<DeviceStage6Result>()

        controller.execute(policy, grant(), request(), "approve-rejected", approved = true, deliver = results::add)
        assertEquals(DeviceStage6ResultStatus.UNAVAILABLE, results.single().status)

        reject = false
        controller.execute(policy, grant(), request(), "approve-retry", approved = true, deliver = results::add)
        assertEquals(DeviceStage6ResultStatus.SUCCESS, results.last().status)
        assertEquals(1, platform.calls)
        controller.close()
    }

    @Test
    fun rejectedExecutorDoesNotAllowApprovalReplay() {
        var reject = true
        val platform = FakePlatform()
        val executor = Executor {
            if (reject) throw RejectedExecutionException()
            it.run()
        }
        val controller = controller(executor, platform)
        val results = mutableListOf<DeviceStage6Result>()

        controller.execute(policy, grant(), request(), "approve-once", approved = true, deliver = results::add)
        reject = false
        controller.execute(policy, grant(), request(), "approve-once", approved = true, deliver = results::add)

        assertEquals(DeviceStage6ResultStatus.UNAVAILABLE, results[0].status)
        assertEquals(DeviceStage6ResultStatus.REJECTED, results[1].status)
        assertEquals(0, platform.calls)
        controller.close()
    }

    @Test fun repeatedQueueRejectionsRetireOnlyTheEndedTaskAndNeverReviveItsApprovals() {
        var reject = true
        val platform = FakePlatform()
        controller(Executor { if (reject) throw RejectedExecutionException() else it.run() }, platform).use { controller ->
            val results = mutableListOf<DeviceStage6Result>()
            fun submit(id: String, generation: Long, expected: DeviceStage6ResultStatus) {
                results.clear()
                controller.execute(policy, grant(generation = generation, taskId = id), request(generation, id),
                    "same-call", approved = true, deliver = results::add)
                assertEquals(expected, results.single().status)
            }
            repeat(100) { index ->
                val id = "task-$index"
                val generation = controller.currentGeneration
                submit(id, generation, DeviceStage6ResultStatus.UNAVAILABLE)
                controller.endTask("unrelated")
                submit(id, generation, DeviceStage6ResultStatus.REJECTED)
                controller.endTask(id)
                controller.endTask(id)
                assertEquals(generation + 1, controller.currentGeneration)
                submit(id, generation, DeviceStage6ResultStatus.EXPIRED)
            }
            assertEquals(0, platform.calls)
            reject = false
            submit("final", controller.currentGeneration, DeviceStage6ResultStatus.SUCCESS)
            controller.endTask("task-99")
            submit("final", controller.currentGeneration, DeviceStage6ResultStatus.REJECTED)
            assertEquals(1, platform.calls)
        }
    }

    @Test fun policyDenialsConsumeTheApprovalBudgetOnlyUntilTheTaskEnds() {
        val platform = FakePlatform()
        controller(Executor { it.run() }, platform).use { controller ->
            val results = mutableListOf<DeviceStage6ResultStatus>()
            repeat(DeviceAgentLimits.MAX_ACTIONS) { index ->
                controller.execute(policy, grant(), request(), "spent-$index", false) { results += it.status }
            }
            controller.execute(policy, grant(), request(), "fresh", true) { results += it.status }
            assertEquals(DeviceAgentLimits.MAX_ACTIONS + 1, results.size)
            assertTrue(results.all { it == DeviceStage6ResultStatus.REJECTED })
            assertEquals(0, platform.calls)
            controller.endTask("task-1")
            val generation = controller.currentGeneration
            controller.execute(policy, grant(generation = generation), request(generation), "fresh", true) { results += it.status }
            assertEquals(DeviceStage6ResultStatus.SUCCESS, results.last())
            assertEquals(1, platform.calls)
        }
    }

    @Test
    fun attachmentOverBudgetIsClearedAndRejected() {
        val platform = FakePlatform(attachment = AiAttachment("image/jpeg", byteArrayOf(1, 2, 3), "data.jpg"))
        val controller = controller(Executor { it.run() }, platform)
        val results = mutableListOf<DeviceStage6Result>()

        controller.execute(policy, grant(), request(), "approve-budget", approved = true, maxAttachmentBytes = 2, deliver = results::add)

        assertEquals(DeviceStage6ResultStatus.FAILED, results.single().status)
        assertEquals(0, platform.attachment!!.bytes[0].toInt())
        assertEquals(0, platform.attachment!!.bytes[2].toInt())
        controller.close()
    }

    @Test
    fun cancellingRunningOperationReachesPlatformCancellation() {
        var queued: Runnable? = null
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val platform = object : DeviceStage6Platform {
            override fun execute(
                request: DeviceStage6OperationRequest,
                maxAttachmentBytes: Int,
                stillValid: () -> Boolean,
                cancellation: DeviceStage6Cancellation,
            ): DeviceStage6Result {
                started.countDown()
                cancellation.register { cancelled.countDown() }
                cancelled.await(5, TimeUnit.SECONDS)
                return DeviceStage6Result(DeviceStage6ResultStatus.EXPIRED, "Task grant expired")
            }
        }
        val controller = controller(Executor { queued = it }, platform)
        val result = mutableListOf<DeviceStage6Result>()
        val handle = controller.execute(policy, grant(), request(), "approve-cancel", approved = true, deliver = result::add)

        val worker = Thread { requireNotNull(queued).run() }
        worker.start()
        assertTrue(started.await(5, TimeUnit.SECONDS))
        handle.cancel()
        assertTrue(cancelled.await(5, TimeUnit.SECONDS))
        worker.join(5_000)
        assertFalse(worker.isAlive)
        assertTrue(result.isEmpty())
        controller.close()
    }

    @Test
    fun lateAttachmentAfterInvalidationIsClearedWithoutDelivery() {
        val platform = FakePlatform(attachment = AiAttachment("image/jpeg", byteArrayOf(7, 8), "late.jpg"))
        var controller: DeviceStage6Controller? = null
        platform.beforeReturn = { controller!!.invalidate() }
        controller = controller(Executor { it.run() }, platform)
        val results = mutableListOf<DeviceStage6Result>()

        controller!!.execute(policy, grant(), request(), "approve-late", approved = true, deliver = results::add)

        assertTrue(results.isEmpty())
        assertEquals(0, platform.attachment!!.bytes[0].toInt())
        assertEquals(0, platform.attachment!!.bytes[1].toInt())
        controller!!.close()
    }

    private fun controller(executor: Executor, platform: DeviceStage6Platform,
        cancellationExecutor: Executor = Executor { it.run() }) = DeviceStage6Controller(
        executor = executor,
        cancellationExecutor = cancellationExecutor,
        platform = platform,
        policy = DeviceStage6PolicyEvaluator { now },
        unlocked = { true },
        foregroundPackage = { "com.example.target" },
    )

    private fun grant(targetId: String = target.id, generation: Long = 1, taskId: String = "task-1") = DeviceStage6Grant(
        taskId = taskId,
        generation = generation,
        taskTargetPackage = "com.example.target",
        capability = DeviceStage6Capability.CONTACTS,
        operations = setOf(DeviceStage6Operation.READ),
        targets = setOf(target.copy(id = targetId)),
        expiresAtElapsedMillis = 5_000,
    )

    private fun request(generation: Long = 1, taskId: String = "task-1") = DeviceStage6OperationRequest(
        taskId = taskId,
        generation = generation,
        taskTargetPackage = "com.example.target",
        capability = DeviceStage6Capability.CONTACTS,
        operation = DeviceStage6Operation.READ,
        target = target,
    )

    private fun notificationRequest(target: dev.zeroinput.ai.api.DeviceStage6Target) = DeviceStage6OperationRequest(
        taskId = "task-1",
        generation = 1,
        taskTargetPackage = "com.example.target",
        capability = DeviceStage6Capability.NOTIFICATIONS,
        operation = DeviceStage6Operation.READ,
        target = target,
    )

    private fun notificationGrant(target: dev.zeroinput.ai.api.DeviceStage6Target) = DeviceStage6Grant(
        taskId = "task-1",
        generation = 1,
        taskTargetPackage = "com.example.target",
        capability = DeviceStage6Capability.NOTIFICATIONS,
        operations = setOf(DeviceStage6Operation.READ),
        targets = setOf(target),
        expiresAtElapsedMillis = now + 1_000,
    )

    private class FakePlatform : DeviceStage6Platform {
        var attachment: AiAttachment? = null
        var beforeReturn: (() -> Unit)? = null
        var calls = 0
        constructor()
        constructor(attachment: AiAttachment) { this.attachment = attachment }
        override fun execute(
            request: DeviceStage6OperationRequest,
            maxAttachmentBytes: Int,
            stillValid: () -> Boolean,
            cancellation: DeviceStage6Cancellation,
        ): DeviceStage6Result {
            if (!stillValid()) return DeviceStage6Result(DeviceStage6ResultStatus.EXPIRED, "Task grant expired")
            calls++
            beforeReturn?.invoke()
            return DeviceStage6Result(DeviceStage6ResultStatus.SUCCESS, "private contact content", attachment)
        }
    }
}
