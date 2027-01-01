package dev.zeroinput.ime.ai.device

import dev.zeroinput.ai.api.*
import org.junit.Assert.*
import org.junit.Test
import java.util.ArrayDeque
import java.util.concurrent.Executor

class DeviceAgentCoordinatorTest {
    @Test fun lastRoundAcceptsOnlyAConclusionAndCannotApproveOrExecuteAnotherAction() {
        for (complete in listOf(true, false)) {
            val fixture = Fixture()
            try {
                val events = mutableListOf<DeviceAgentEvent>()
                fixture.coordinator.start("Tap Continue", target.packageName, fixture.policy, events::add)
                fixture.drain()
                val last = DeviceAgentLimits.MAX_MODEL_ROUNDS - 1
                repeat(last + 1) { index ->
                    val frame = fixture.provider.requests[index].snapshot
                    val id = "tap-$index"
                    val response = if (index == last && complete) {
                        DeviceAgentModelResponse("Finished", emptyList(), completed = true)
                    } else {
                        val call = DeviceActionCall(id, "click", frame.snapshotId, mapOf("element_ref" to "0"), index)
                        DeviceAgentModelResponse(null, listOf(call), completed = false)
                    }
                    fixture.provider.complete(index, response)
                    fixture.drain()
                    assertEquals(index < last, fixture.coordinator.approve(id, true))
                    fixture.drain()
                }
                assertFalse(fixture.coordinator.hasActiveTask)
                assertEquals(last + 1, fixture.provider.requests.size)
                assertEquals(last, fixture.port.actions)
                assertEquals(last, events.count { it is DeviceAgentEvent.ApprovalRequired })
                assertEquals(last, events.count { it is DeviceAgentEvent.ActionFinished })
                val terminal = if (complete) DeviceAgentEvent.Completed("Finished")
                    else DeviceAgentEvent.Failed(DeviceAgentDescriptions().roundLimit)
                assertEquals(terminal, events.last())
            } finally { fixture.close() }
        }
    }

    @Test fun textOnlyModelNeverOffersSensorsOrStartsScreenshotCapture() {
        val fixture = Fixture()
        val sensor = fixture.policy.copy(stage6DisclosureAccepted = true,
            stage6Capabilities = setOf(DeviceStage6Capability.CAMERA, DeviceStage6Capability.MICROPHONE))
        fixture.coordinator.start("Public task", target.packageName, sensor.copy(allowScreenshots = true)) {}
        fixture.drain()
        assertTrue(fixture.provider.requests.isEmpty())
        assertFalse(fixture.coordinator.hasActiveTask)
        fixture.coordinator.start("Public task", target.packageName, sensor) {}
        fixture.drain()
        assertTrue(fixture.provider.requests.single().tools.none { it.name.startsWith("capture_") })
        fixture.close()
    }

    @Test fun sensorToolsRequireBothPlatformPermissionAndTheCurrentModelAtApproval() {
        val f = Fixture(media = DeviceModelMedia(images = true))
        val sensor = f.policy.copy(stage6DisclosureAccepted = true,
            stage6Capabilities = setOf(DeviceStage6Capability.CAMERA, DeviceStage6Capability.MICROPHONE))
        f.coordinator.start("Public task", target.packageName, sensor) {}
        f.drain()
        val request = f.provider.requests.single()
        assertTrue(request.tools.any { it.name == "capture_camera" })
        assertFalse(request.tools.any { it.name == "capture_microphone" })
        f.media = DeviceModelMedia()
        val call = DeviceActionCall("capture", "capture_camera", request.snapshot.snapshotId, emptyMap(), 0)
        f.provider.complete(0, DeviceAgentModelResponse(null, listOf(call), completed = false))
        f.drain()
        assertNull(f.port.approval)
        assertFalse(f.coordinator.hasActiveTask)
        f.close()

        val blocked = Fixture(media = DeviceModelMedia(images = true, audio = true), sensors = false)
        blocked.coordinator.start("Public task", target.packageName, sensor) {}
        blocked.drain()
        assertTrue(blocked.provider.requests.single().tools.none { it.name.startsWith("capture_") })
        blocked.close()
    }

    @Test fun listMarkerMustBeRepresentableInTheTrimmedSnapshotText() {
        assertNull(DeviceListWorkflow.create(" Public marker"))
        assertNull(DeviceListWorkflow.create("Public marker\u3000"))
        assertNotNull(DeviceListWorkflow.create("Public marker"))
    }

    private val target = DeviceWindowIdentity("com.example.app", 7)
    private val policy = DeviceAgentPolicy(
        enabled = true,
        disclosureAccepted = true,
        scope = DeviceCapabilityScope.FULL_SUPPORT,
        approvalMode = DeviceApprovalMode.EACH_ACTION,
    )

    @Test fun localListRequiresExplicitConsentUnderAutomaticPolicyAndNeverCallsProvider() {
        val fixture = Fixture()
        fixture.port.listMode = true
        val events = mutableListOf<DeviceAgentEvent>()
        val selected = fixture.policy.copy(approvalMode = DeviceApprovalMode.SAFE_AUTOMATIC, allowScreenshots = true)
        fixture.coordinator.startListWorkflow(target.packageName, selected,
            checkNotNull(DeviceListWorkflow.create("Public lower marker")), events::add)
        fixture.drain()
        val approval = events.filterIsInstance<DeviceAgentEvent.ApprovalRequired>().single()
        val frame = checkNotNull(fixture.port.lastFrame)
        val owner = checkNotNull(fixture.broker.windowEventLease())
        var early: DeviceActionResult? = null
        fixture.broker.perform(owner, fixture.broker.currentGeneration, approval.call, frame) { early = it }
        assertEquals(DeviceActionResultStatus.REJECTED, early?.status)
        assertEquals(0, fixture.port.actions)
        val oldCallback = checkNotNull(fixture.port.approval)
        oldCallback(true)
        fixture.drain()
        assertEquals(1, fixture.port.actions)
        assertTrue(fixture.coordinator.hasActiveTask)
        checkNotNull(fixture.settle).invoke()
        fixture.drain()
        assertEquals("The marker is visible after one scroll.", events.filterIsInstance<DeviceAgentEvent.Completed>().single().message)
        assertTrue(fixture.port.lastFrame?.snapshotId != frame.snapshotId)
        oldCallback(true)
        assertEquals(1, fixture.port.actions)
        assertTrue(fixture.provider.requests.isEmpty())
        assertFalse(fixture.coordinator.hasActiveTask)
        fixture.close()
    }

    @Test fun localListStopsOnMissingWindowProtectedFrameOrUnconfirmedDispatch() {
        for (scenario in listOf("missing", "protected", "uncertain")) {
            val fixture = Fixture()
            fixture.port.listMode = true
            fixture.port.sensitive = scenario == "protected"
            if (scenario == "missing") fixture.port.window = null
            fixture.port.actionStatus = DeviceActionResultStatus.EXPIRED
            val events = mutableListOf<DeviceAgentEvent>()
            fixture.coordinator.startListWorkflow(target.packageName, fixture.policy,
                checkNotNull(DeviceListWorkflow.create("Public lower marker")), events::add)
            fixture.drain()
            if (scenario == "uncertain") {
                val old = checkNotNull(fixture.port.approval)
                old(true)
                fixture.drain()
                old(true)
                assertEquals(1, fixture.port.actions)
            } else {
                assertNull(fixture.port.approval)
                assertEquals(0, fixture.port.actions)
            }
            assertTrue(events.last() is DeviceAgentEvent.Failed)
            assertFalse(fixture.coordinator.hasActiveTask)
            assertNull(fixture.settle)
            assertTrue(fixture.provider.requests.isEmpty())
            fixture.close()
        }
    }

    @Test fun localListCannotApproveAChangedWindowOrRevokeAndStartAgain() {
        val fixture = Fixture()
        fixture.port.listMode = true
        fixture.coordinator.startListWorkflow(target.packageName, fixture.policy,
            checkNotNull(DeviceListWorkflow.create("Public lower marker"))) {}
        fixture.drain()
        val old = checkNotNull(fixture.port.approval)
        val owner = checkNotNull(fixture.broker.windowEventLease())
        fixture.port.window = target.copy(windowId = 8)
        fixture.broker.observeWindowEvent(owner, fixture.port.window, contentChanged = false)
        old(true)
        fixture.drain()
        assertFalse(fixture.coordinator.hasActiveTask)
        assertEquals(0, fixture.port.actions)
        assertTrue(fixture.provider.requests.isEmpty())
        fixture.close()
    }

    @Test fun nextTaskCannotStealThePreviousOutcomeOrInheritItsTimeline() {
        val descriptions = DeviceAgentDescriptions()
        for (outcome in listOf(DeviceAgentEvent.Completed("Public result"), DeviceAgentEvent.Failed(descriptions.expired),
            DeviceAgentEvent.State(DeviceAgentState.PAUSED, descriptions.cancelled))) {
            val f = Fixture()
            try {
                val previous = mutableListOf<DeviceAgentEvent>()
                val timeline = mutableListOf<DeviceAgentEvent>()
                val next = mutableListOf<DeviceAgentEvent>()
                f.coordinator.observe(timeline::add)
                f.coordinator.start("First task", target.packageName, f.policy, previous::add)
                f.drain()
                previous.clear()
                timeline.clear()
                when (outcome) {
                    is DeviceAgentEvent.Completed -> f.provider.complete(0,
                        DeviceAgentModelResponse(outcome.message, emptyList(), completed = true))
                    is DeviceAgentEvent.Failed -> checkNotNull(f.deadline).invoke()
                    else -> f.coordinator.stop()
                }
                assertFalse(f.coordinator.hasActiveTask)
                f.coordinator.start("Second task", target.packageName, f.policy, next::add)
                f.drain()
                assertEquals(listOf(outcome), previous)
                assertTrue(f.coordinator.hasActiveTask)
                assertTrue(next.isNotEmpty())
                assertFalse(outcome in next)
                assertEquals(next, timeline)
            } finally { f.close() }
        }
    }

    @Test fun retainedTimelineAndReattachedReplayResetExactlyOnceWhenAnotherCallerStartsATask() {
        val f = Fixture()
        try {
            val retained = mutableListOf<DeviceAgentEvent>()
            val recreated = mutableListOf<DeviceAgentEvent>()
            var resets = 0
            var replayResets = 0
            f.coordinator.observeTimeline { event, newTask ->
                if (newTask) { retained.clear(); resets++ }
                retained += event
            }
            f.coordinator.start("First task", target.packageName, f.policy) {}
            f.drain()
            f.provider.complete(0, DeviceAgentModelResponse("Public result", emptyList(), completed = true))
            f.drain()
            assertTrue(retained.last() is DeviceAgentEvent.Completed)
            assertEquals(1, resets)
            f.coordinator.observeTimeline { event, newTask ->
                if (newTask) { recreated.clear(); replayResets++ }
                recreated += event
            }
            assertEquals(listOf(DeviceAgentEvent.State(DeviceAgentState.COMPLETED, "Task completed")), recreated)
            val second = mutableListOf<DeviceAgentEvent>()
            f.coordinator.start("Second task", target.packageName, f.policy, second::add)
            f.drain()
            assertTrue(second.size > 1)
            assertEquals(second, retained)
            assertEquals(second, recreated)
            assertEquals(2, resets)
            assertEquals(2, replayResets)
        } finally { f.close() }
    }

    @Test fun replacementDropsUndeliveredProgressAndClosingRevokesPendingOutcomes() {
        val f = Fixture()
        try {
            val first = mutableListOf<DeviceAgentEvent>()
            val second = mutableListOf<DeviceAgentEvent>()
            f.coordinator.start("First task", target.packageName, f.policy, first::add)
            f.coordinator.stop()
            f.coordinator.start("Second task", target.packageName, f.policy, second::add)
            f.drain()
            assertEquals(DeviceAgentState.PAUSED, (first.single() as DeviceAgentEvent.State).state)
            assertTrue(second.isNotEmpty())
            second.clear()
            f.coordinator.stop()
            f.coordinator.close()
            f.drain()
            assertTrue(second.isEmpty())
        } finally { f.close() }
    }

    @Test fun reattachingBetweenEmissionAndDispatchReceivesEachStateOnlyOnce() {
        val f = Fixture()
        try {
            val live = mutableListOf<DeviceAgentEvent>()
            val reattached = mutableListOf<DeviceAgentEvent>()
            f.coordinator.observe(live::add)
            f.coordinator.start("Public task", target.packageName, f.policy) {}
            val subscription = f.coordinator.observe(reattached::add)
            assertTrue(reattached.isNotEmpty())
            f.drain()
            assertEquals(live, reattached)
            f.coordinator.stop()
            subscription.close()
            val resumed = mutableListOf<DeviceAgentEvent>()
            f.coordinator.observe(resumed::add)
            f.drain()
            assertEquals(listOf(live.last()), resumed)
            assertEquals(live.dropLast(1), reattached)
        } finally { f.close() }
    }

    @Test fun lateObserverGetsOnlyTheGenericCompletionEvenBeforeDispatch() {
        val f = Fixture()
        try {
            val events = mutableListOf<DeviceAgentEvent>()
            f.coordinator.start("Public task", target.packageName, f.policy, events::add)
            f.drain()
            f.provider.complete(0, DeviceAgentModelResponse("Public answer", emptyList(), completed = true))
            val replay = mutableListOf<DeviceAgentEvent>()
            f.coordinator.observe(replay::add)
            f.drain()
            assertTrue(events.last() is DeviceAgentEvent.Completed)
            assertEquals(listOf(DeviceAgentEvent.State(DeviceAgentState.COMPLETED, "Task completed")), replay)
        } finally { f.close() }
    }

    @Test
    fun completedTaskReplaysOnlyGenericOutcomeWithoutAnswerOrRestart() {
        val fixture = Fixture()
        fixture.coordinator.start("Public task", target.packageName, fixture.policy) {}
        fixture.drain()
        fixture.provider.complete(0, DeviceAgentModelResponse("Public final answer", emptyList(), completed = true))
        fixture.drain()
        val replay = mutableListOf<DeviceAgentEvent>()
        fixture.coordinator.observe(replay::add)
        assertEquals(listOf(DeviceAgentEvent.State(DeviceAgentState.COMPLETED, "Task completed")), replay)
        assertEquals(1, fixture.provider.requests.size)
        assertFalse(fixture.coordinator.hasActiveTask)
        fixture.close()
    }

    @Test
    fun recreationObserverReattachesWithoutStartingAnotherProviderRequest() {
        val fixture = Fixture()
        val firstObserver = mutableListOf<DeviceAgentEvent>()
        fixture.coordinator.observe(firstObserver::add)
        fixture.coordinator.start("Tap Continue", target.packageName, fixture.policy) {}
        fixture.drain()
        assertEquals(1, fixture.provider.requests.size)

        firstObserver.clear()
        val reattachedEvents = mutableListOf<DeviceAgentEvent>()
        val observer = fixture.coordinator.observe(reattachedEvents::add)

        assertTrue(reattachedEvents.any { it is DeviceAgentEvent.State })
        assertEquals(1, fixture.provider.requests.size)
        observer.close()
        fixture.close()
    }

    @Test
    fun approvedActionIsBoundToFreshSnapshotAndResultIsIncludedInNextTurn() {
        val fixture = Fixture()
        fixture.coordinator.start("Tap Continue", target.packageName, fixture.policy) {}
        fixture.drain()
        val snapshot = fixture.provider.requests.single().snapshot
        val call = DeviceActionCall(
            callId = "call-1",
            toolName = "click",
            snapshotId = snapshot.snapshotId,
            arguments = mapOf("element_ref" to "0"),
            round = 0,
        )
        fixture.provider.complete(0, DeviceAgentModelResponse(null, listOf(call), completed = false))
        fixture.drain()

        val approval = requireNotNull(fixture.port.approval)
        assertTrue(fixture.coordinator.approve("call-1", true))
        assertFalse(fixture.coordinator.approve("call-1", true))
        fixture.drain()

        assertEquals(1, fixture.port.actions)
        assertEquals(2, fixture.provider.requests.size)
        val turn = fixture.provider.requests.last().history.single()
        assertEquals("call-1", turn.call.callId)
        assertEquals(DeviceActionResultStatus.SUCCESS, turn.result.status)
        approval.invoke(true)
        assertEquals(1, fixture.port.actions)
        fixture.close()
    }

    @Test
    fun locallyRejectedActionBecomesModelFeedbackInsteadOfEndingTask() {
        val fixture = Fixture()
        val events = mutableListOf<DeviceAgentEvent>()
        fixture.coordinator.start("Tap Continue", target.packageName, fixture.policy, events::add)
        fixture.drain()
        val snapshotId = fixture.provider.requests.single().snapshot.snapshotId
        val invalid = DeviceActionCall(
            "invalid-action", "click", snapshotId, mapOf("element_ref" to "missing"), 0,
        )
        fixture.provider.complete(0, DeviceAgentModelResponse(null, listOf(invalid), completed = false))
        fixture.drain()

        assertTrue(fixture.coordinator.hasActiveTask)
        assertEquals(2, fixture.provider.requests.size)
        assertTrue(events.any {
            it is DeviceAgentEvent.ActionFinished && it.result.status == DeviceActionResultStatus.REJECTED
        })
        fixture.close()
    }

    @Test
    fun cancellationDiscardsLateProviderResponseAndDoesNotExecuteAction() {
        val fixture = Fixture()
        val events = mutableListOf<DeviceAgentEvent>()
        val handle = fixture.coordinator.start("Tap Continue", target.packageName, fixture.policy, events::add)
        fixture.drain()
        assertEquals(1, fixture.provider.requests.size)

        handle.cancel()
        fixture.provider.complete(0, clickResponse(fixture.provider.requests.single().snapshot.snapshotId))
        fixture.drain()

        assertFalse(fixture.coordinator.hasActiveTask)
        assertEquals(0, fixture.port.actions)
        assertTrue(events.any { it is DeviceAgentEvent.State && it.state == DeviceAgentState.PAUSED })
        assertFalse(events.any { it is DeviceAgentEvent.Failed || it is DeviceAgentEvent.State && it.state == DeviceAgentState.FAILED })
        fixture.close()
    }

    @Test
    fun taskDeadlineRevokesProviderAndSnapshotState() {
        val fixture = Fixture()
        fixture.coordinator.start("Tap Continue", target.packageName, fixture.policy) {}
        fixture.drain()
        assertTrue(fixture.coordinator.hasActiveTask)

        fixture.deadline?.invoke()
        fixture.drain()

        assertFalse(fixture.coordinator.hasActiveTask)
        assertEquals(1, fixture.provider.cancelled)
        assertEquals(0, fixture.port.actions)
        fixture.close()
    }

    @Test
    fun providerSubmissionFailureFinishesTaskWithoutLeakingActiveState() {
        val fixture = Fixture(providerFailure = true)
        val events = mutableListOf<DeviceAgentEvent>()
        fixture.coordinator.start("Tap Continue", target.packageName, fixture.policy, events::add)
        fixture.drain()

        assertFalse(fixture.coordinator.hasActiveTask)
        assertTrue(events.any { it is DeviceAgentEvent.Failed })
        fixture.close()
    }

    @Test
    fun providerRequestReceivesIndependentAttachmentBytes() {
        val fixture = Fixture()
        val attachment = dev.zeroinput.ai.api.AiAttachment("text/plain", "fixture".toByteArray(), "note.txt")
        fixture.coordinator.start("Read selected file", target.packageName, fixture.policy,
            attachments = listOf(attachment), listener = {})
        fixture.drain()
        fixture.port.approval?.invoke(true)
        fixture.drain()

        val requestAttachment = fixture.provider.requests.single().attachments.single()
        assertEquals("fixture", String(requestAttachment.bytes))
        assertTrue(attachment.bytes.all { it != 0.toByte() })
        fixture.close()
    }

    @Test
    fun stage6AttachmentRemainsReadableUntilProviderOwnsRequest() {
        val attachment = dev.zeroinput.ai.api.AiAttachment("image/jpeg", byteArrayOf(9, 8, 7), "selected.jpg")
        val stage6 = DeviceStage6Controller(
            cancellationExecutor = Executor { it.run() },
            executor = Executor { it.run() },
            platform = object : DeviceStage6Platform {
                override fun execute(
                    request: DeviceStage6OperationRequest,
                    maxAttachmentBytes: Int,
                    stillValid: () -> Boolean,
                    cancellation: DeviceStage6Cancellation,
                ) = if (stillValid()) {
                    DeviceStage6Result(DeviceStage6ResultStatus.SUCCESS, "Selected data is ready", attachment)
                } else DeviceStage6Result(DeviceStage6ResultStatus.EXPIRED, "Task grant expired")
            },
            unlocked = { true },
            foregroundPackage = { target.packageName },
        )
        val fixture = Fixture(stage6Controller = stage6, media = DeviceModelMedia(images = true))
        val stage6Policy = fixture.policy.copy(
            stage6DisclosureAccepted = true,
            stage6Capabilities = setOf(DeviceStage6Capability.CONTACTS),
        )
        fixture.coordinator.start("Read the selected contact", target.packageName, stage6Policy) {}
        fixture.drain()
        val snapshotId = fixture.provider.requests.single().snapshot.snapshotId
        val call = DeviceActionCall("stage6-call", "read_contact", snapshotId,
            mapOf("display_name" to "Alice"), 0)
        fixture.provider.complete(0, DeviceAgentModelResponse(null, listOf(call), completed = false))
        fixture.drain()
        assertTrue(fixture.coordinator.approve("stage6-call", true))
        fixture.drain()

        val sent = fixture.provider.requests.last().attachments.single()
        assertArrayEquals(byteArrayOf(9, 8, 7), sent.bytes)
        assertArrayEquals(byteArrayOf(0, 0, 0), attachment.bytes)
        fixture.close()
    }

    @Test fun calendarWritesUseExactlyTheOnceApprovedValues() {
        val writes = mutableListOf<DeviceStage6OperationRequest>()
        val controller = DeviceStage6Controller(Executor { it.run() }, object : DeviceStage6Platform {
            override fun execute(request: DeviceStage6OperationRequest, maxAttachmentBytes: Int,
                stillValid: () -> Boolean, cancellation: DeviceStage6Cancellation): DeviceStage6Result {
                writes += request
                return DeviceStage6Result(DeviceStage6ResultStatus.SUCCESS, "Done")
            }
        }, unlocked = { true }, foregroundPackage = { target.packageName }, cancellationExecutor = Executor { it.run() })
        val f = Fixture(stage6Controller = controller)
        val events = mutableListOf<DeviceAgentEvent>()
        val policy = f.policy.copy(stage6DisclosureAccepted = true, stage6Capabilities = setOf(DeviceStage6Capability.CALENDAR))
        f.coordinator.start("Schedule", target.packageName, policy, events::add)
        f.drain()
        val description = "s".repeat(161)
        val title = "t".repeat(128)
        val call = DeviceActionCall("calendar", "create_calendar_event", "frame", mapOf(
            "calendar_name" to "Public", "title" to title + "x", "description" to description,
            "start_epoch_ms" to "1000", "end_epoch_ms" to "2000",
        ), 0)
        f.provider.complete(0, DeviceAgentModelResponse(null, listOf(call), completed = false))
        f.drain()
        assertTrue(writes.isEmpty())
        val approval = events.filterIsInstance<DeviceAgentEvent.ApprovalRequired>().single()
        assertEquals(title, approval.call.arguments["title"])
        assertTrue(title in approval.description && title + "x" !in approval.description)
        assertTrue(description in approval.description)
        assertTrue(f.coordinator.approve(call.callId, true))
        f.drain()
        assertEquals(title, writes.single().fields["title"])
        assertEquals(description, writes.single().fields["description"])
        assertFalse(f.coordinator.approve(call.callId, true))
        f.close()
    }

    @Test fun unusableSelectedTargetIsRejectedBeforeApprovalOrModelAccess() {
        val f = Fixture()
        var released = 0
        val events = mutableListOf<DeviceAgentEvent>()
        val files = DeviceStage6Capability.FILES
        val policy = f.policy.copy(stage6DisclosureAccepted = true, stage6Capabilities = setOf(files))
        f.coordinator.start("Read", target.packageName, policy, emptyList(),
            stage6Targets = mapOf(files to "content://fixture/".padEnd(257, 'x')),
            releaseStage6Targets = { released++ }, listener = events::add)
        f.drain()
        assertTrue(events.last() is DeviceAgentEvent.Failed)
        assertEquals(1, released)
        assertNull(f.port.approval)
        assertTrue(f.provider.requests.isEmpty())
        assertFalse(f.coordinator.hasActiveTask)
        f.close()
    }

    private fun clickResponse(snapshotId: String) = DeviceAgentModelResponse(
        message = null,
        calls = listOf(DeviceActionCall("call-1", "click", snapshotId, mapOf("element_ref" to "0"), 0)),
        completed = false,
    )

    private inner class Fixture(
        private val providerFailure: Boolean = false,
        private val stage6Controller: DeviceStage6Controller? = null,
        var media: DeviceModelMedia = DeviceModelMedia(),
        sensors: Boolean = true,
    ) {
        val queue = ArrayDeque<() -> Unit>()
        val provider = FakeProvider(providerFailure)
        val port = FakePort()
        var deadline: (() -> Unit)? = null
        var settle: (() -> Unit)? = null
        val policy = this@DeviceAgentCoordinatorTest.policy
        val broker = DeviceAgentAccessibilityBroker(
            executor = Executor { it.run() },
            post = { action -> queue.addLast(action); true },
        )
        val coordinator = DeviceAgentCoordinator(
            provider = provider,
            broker = broker,
            executor = Executor { it.run() },
            post = { action -> queue.addLast(action); true },
            schedule = { delay, action ->
                if (delay == 250L) { settle = action; AutoCloseable { settle = null } }
                else { deadline = action; AutoCloseable { deadline = null } }
            },
            stage6Controller = stage6Controller,
            modelMedia = { media }, sensorAvailable = { sensors },
        )

        init { broker.attach(port) }

        fun drain() {
            var count = 0
            while (queue.isNotEmpty()) {
                check(++count <= 100) { "Main queue did not settle" }
                queue.removeFirst().invoke()
            }
        }

        fun close() { coordinator.close(); broker.close(); stage6Controller?.close(); provider.clear() }
    }

    private class FakeProvider(var shouldThrow: Boolean = false) : DeviceAgentProvider {
        val requests = mutableListOf<DeviceAgentModelRequest>()
        private val callbacks = mutableListOf<(DeviceAgentProviderEvent) -> Unit>()
        var cancelled = 0

        override fun request(
            request: DeviceAgentModelRequest,
            listener: (DeviceAgentProviderEvent) -> Unit,
        ): AiRequestHandle {
            if (shouldThrow) throw IllegalStateException("provider unavailable")
            requests += request
            callbacks += listener
            listener(DeviceAgentProviderEvent.Started)
            return object : AiRequestHandle { override fun cancel() { cancelled++ } }
        }

        fun complete(index: Int, response: DeviceAgentModelResponse) {
            callbacks[index](DeviceAgentProviderEvent.Completed(response))
        }

        fun clear() {
            requests.flatMap(DeviceAgentModelRequest::attachments).forEach { it.bytes.fill(0) }
        }
    }

    private class FakePort : DeviceAgentAccessibilityPort {
        var approval: ((Boolean) -> Unit)? = null
        var actions = 0
        private var snapshotNumber = 0
        var listMode = false
        var sensitive = false
        var window: DeviceWindowIdentity? = DeviceWindowIdentity("com.example.app", 7)
        var lastFrame: DeviceScreenSnapshot? = null
        var actionStatus = DeviceActionResultStatus.SUCCESS

        override fun currentWindow() = window
        override fun unlocked() = true
        override fun snapshot(includeScreenshot: Boolean, current: () -> Boolean): DeviceScreenSnapshot {
            check(current())
            val number = ++snapshotNumber
            val list = if (listMode) listOf(DeviceElement(
                ref = "0", role = "ScrollView", label = null, text = null,
                bounds = DeviceBounds(0, 0, 200, 400), clickable = false, longClickable = false,
                scrollable = true, editable = false, password = false, sensitive = false, enabled = true,
            ), DeviceElement(
                ref = "0.0", role = "TextView", label = null,
                text = if (sensitive) null else if (actions == 0) "Public upper list" else "Public lower marker",
                bounds = DeviceBounds(5, 5, 120, 70), clickable = false, longClickable = false,
                scrollable = false, editable = sensitive, password = sensitive, sensitive = sensitive, enabled = true,
            )) else null
            if (listMode) check(!includeScreenshot)
            return DeviceScreenSnapshot(
                packageName = "com.example.app",
                windowId = 7,
                snapshotId = "snapshot-$number",
                elements = list ?: listOf(DeviceElement(
                    ref = "0", role = "Button", label = "Continue", text = "Continue",
                    bounds = DeviceBounds(0, 0, 40, 40), clickable = true, longClickable = false,
                    scrollable = false, editable = false, password = false, sensitive = false, enabled = true,
                )),
            ).also { lastFrame = it }
        }

        override fun perform(
            call: DeviceActionCall,
            snapshot: DeviceScreenSnapshot,
            current: () -> Boolean,
        ): DeviceActionResult {
            check(current())
            actions++
            return DeviceActionResult(call.callId, actionStatus, "Action completed")
        }

        override fun presentApproval(title: String, details: String, decide: (Boolean) -> Unit) { approval = decide }
        override fun showStatus(message: String) = Unit
        override fun clearOverlay() { approval = null }
    }
}
