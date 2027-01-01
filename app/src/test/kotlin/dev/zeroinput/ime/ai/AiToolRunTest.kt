package dev.zeroinput.ime.ai

import dev.zeroinput.ai.api.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AiToolRunTest {
    @Test fun fileSearchRejectsInvalidQueriesBeforeApprovalAndAcceptsSupplementaryCharactersAtTheLimit() {
        val tool = AiFileTools.definitions(listOf("file1")).single { it.name == AiFileTools.SEARCH }
        for (query in listOf(" ", "🙂".repeat(257), "🙂".repeat(256))) {
            val f = Fixture()
            f.start(tool)
            val args = """{"file":"file1","query":"$query","ignore_case":false}"""
            f.reply(AiToolResponse("", AiToolCall("search", tool.name, args)))
            if (query.codePointCount(0, query.length) == 256) {
                assertEquals(AiToolRunState.APPROVAL, f.events.last().state)
            } else {
                assertEquals(AiToolRunFailure.INVALID_CALL, f.events.last().failure)
                assertTrue(f.events.none { it.state == AiToolRunState.APPROVAL })
            }
            assertEquals(0, f.executions)
            f.run.close()
        }
    }

    @Test fun queuedTerminalKeepsOnlyItsInterruptionOnRevocationAndNeverReplaysTheAction() {
        for ((effect, outcome) in listOf(AiToolEffect.WRITE to AiTaskInterruption.UNCERTAIN,
            AiToolEffect.REMOTE to AiTaskInterruption.REMOTE_UNCERTAIN)) {
            for (stop in listOf(false, true)) {
                val ui = ArrayDeque<() -> Unit>()
                fun drain() { while (ui.isNotEmpty()) ui.removeFirst()() }
                val f = Fixture(effect) { ui.add(it); true }
                f.start(); drain()
                f.reply(AiToolResponse("", f.call())); drain()
                assertTrue(f.run.approve(requireNotNull(f.events.last().approval), true)); drain()
                if (stop) assertEquals(outcome, f.run.stop()) else {
                    requireNotNull(f.deliver).invoke(AiToolResult("call", AiToolResultStatus.UNKNOWN, "Public fixture"))
                    ui.removeFirst()()
                }
                assertTrue(f.run.running)
                assertEquals(outcome, f.run.interruption())
                f.run.stop()
                assertEquals(outcome, f.run.stop(report = false))
                assertNull(f.run.stop(report = false))
                assertNull(f.run.interruption())
                f.events.clear()
                f.start()
                drain()
                assertEquals(listOf(AiToolRunState.THINKING), f.events.map { it.state })
                assertEquals(1, f.executions)
                assertEquals(2, f.requests.size)
                f.run.close()
            }
        }
    }

    @Test fun stoppedDocumentRunReturnsBeforeProviderCloseAndDropsLateResults() {
        val work = ArrayDeque<Runnable>()
        val handle = AiDocumentToolHandle(java.util.concurrent.Executor { work.add(it) })
        val f = Fixture(AiToolEffect.WRITE)
        f.executionHandle = handle
        f.start()
        f.reply(AiToolResponse("", f.call()))
        f.run.approve(requireNotNull(f.events.last().approval), true)
        val current = requireNotNull(f.current)
        val callback = requireNotNull(f.deliver)
        var closed = false
        handle.signal.setOnCancelListener {
            closed = true
            callback(AiToolResult("call", AiToolResultStatus.SUCCESS, "Late"))
        }
        assertEquals(AiTaskInterruption.STOPPED, f.run.stop())
        assertFalse(current())
        assertFalse(closed)
        f.start()
        work.single().run()
        assertTrue(closed)
        assertEquals(AiToolRunState.THINKING, f.events.last().state)
        assertEquals(2, f.requests.size)
    }

    @Test fun cancellationAndFailureUseActualRemoteDispatchState() {
        for (dispatched in listOf(false, true)) {
            val f = Fixture(AiToolEffect.REMOTE)
            f.executionHandle = object : AiDispatchHandle {
                override val dispatched = dispatched
                override fun cancel() = Unit
            }
            f.start()
            f.reply(AiToolResponse("", f.call()))
            f.run.approve(requireNotNull(f.events.last().approval), true)
            assertEquals(if (dispatched) AiTaskInterruption.REMOTE_UNCERTAIN else AiTaskInterruption.STOPPED, f.run.interruption())
            val status = if (dispatched) AiToolResultStatus.UNKNOWN else AiToolResultStatus.CATALOG_CHANGED
            requireNotNull(f.deliver).invoke(AiToolResult("call", status, ""))
            assertEquals(if (dispatched) AiToolRunFailure.REMOTE_UNCERTAIN else AiToolRunFailure.CATALOG_CHANGED, f.events.last().failure)
            assertEquals(1, f.requests.size)
        }
    }

    @Test fun saveAsRejectsInvalidNamesAndBrokenUnicodeBeforeApproval() {
        val save = AiFileTools.definitions(emptyList()).single()
        for (args in listOf(
            """{"name":"report.pdf","content":"public"}""",
            """{"name":"a/b.md","content":"public"}""",
            """{"name":"report.md","content":"\ud800"}""",
            """{"name":"report.md","content":"\udc00"}""",
        )) {
            val f = Fixture()
            f.start(save)
            f.reply(AiToolResponse("", AiToolCall("save", save.name, args)))
            assertEquals(AiToolRunFailure.INVALID_CALL, f.events.last().failure)
            assertTrue(f.events.none { it.state == AiToolRunState.APPROVAL })
            assertEquals(0, f.executions)
        }
        val valid = Fixture()
        valid.start(save)
        valid.reply(AiToolResponse("", AiToolCall("save", save.name, """{"name":"report.md","content":"\ud83d\ude00"}""")))
        assertEquals(AiToolRunState.APPROVAL, valid.events.last().state)
    }

    @Test fun rejectedUiDeliveryPreventsNetworkDispatchAndQueuedApprovalsDisappearAfterStop() {
        val f = Fixture(); var requests = 0
        var deliver: (Result<AiToolResponse>) -> Unit = {}
        val provider = object : AiToolProvider {
            override fun request(request: AiToolRequest, completed: (Result<AiToolResponse>) -> Unit): AiRequestHandle {
                requests++; deliver = completed; return f.handle()
            }
        }
        val executor = object : AiToolExecutor {
            override fun execute(call: AiToolCall, current: () -> Boolean, completed: (AiToolResult) -> Unit) = f.handle()
        }
        var released = 0
        val rejected = AiToolRun(provider, { true }, { false }, { _, _ -> AutoCloseable {} }, {}, { released++ })
        rejected.start(AiToolRequest("Public task", listOf(f.definition)), mapOf("read" to executor))
        assertEquals(0, requests); assertFalse(rejected.running)
        assertEquals(1, released)
        val ui = ArrayDeque<() -> Unit>(); val events = mutableListOf<AiToolRunEvent>()
        val queued = AiToolRun(provider, { true }, { ui.add(it); true }, { _, _ -> AutoCloseable {} }, events::add)
        queued.start(AiToolRequest("Public task", listOf(f.definition)), mapOf("read" to executor))
        ui.removeFirst()()
        deliver(Result.success(AiToolResponse("", f.call())))
        ui.removeFirst()()
        events.clear()
        queued.stop()
        while (ui.isNotEmpty()) ui.removeFirst()()
        assertEquals(listOf(AiToolRunState.STOPPED), events.map { it.state })
    }

    @Test fun ordinaryStopsPreserveOneTerminalAndRevocationSuppressesIt() {
        for (revoke in listOf(true, false)) {
            val f = Fixture()
            var deliver: (Result<AiToolResponse>) -> Unit = {}
            val provider = object : AiToolProvider {
                override fun request(request: AiToolRequest, completed: (Result<AiToolResponse>) -> Unit): AiRequestHandle {
                    deliver = completed
                    return f.handle()
                }
            }
            val executor = object : AiToolExecutor {
                override fun execute(call: AiToolCall, current: () -> Boolean, completed: (AiToolResult) -> Unit) = f.handle()
            }
            val ui = ArrayDeque<() -> Unit>()
            val events = mutableListOf<AiToolRunEvent>()
            val queued = AiToolRun(provider, { true }, { ui.add(it); true }, { _, _ -> AutoCloseable {} }, events::add)
            queued.start(AiToolRequest("Public task", listOf(f.definition)), mapOf("read" to executor))
            ui.removeFirst()()
            deliver(Result.success(AiToolResponse("done")))
            ui.removeFirst()()
            assertTrue(queued.running)
            assertFalse(queued.start(AiToolRequest("Next", listOf(f.definition)), mapOf("read" to executor)))
            assertTrue(ui.isNotEmpty())
            repeat(2) { queued.stop(report = !revoke) }
            while (ui.isNotEmpty()) ui.removeFirst()()
            assertEquals(if (revoke) 0 else 1, events.count { it.state == AiToolRunState.COMPLETED })
            assertFalse(queued.running)
            assertTrue(queued.start(AiToolRequest("Next", listOf(f.definition)), mapOf("read" to executor)))
            queued.close()
        }
    }

    @Test fun modelCannotExecuteBeforeApprovalAndRejectedCallsAreNotDispatched() {
        val f = Fixture(); f.start(); f.reply(AiToolResponse("", f.call()))
        assertEquals(0, f.executions)
        val approval = f.events.last().approval!!
        assertFalse(f.run.approve("forged", true)); assertEquals(0, f.executions)
        assertTrue(f.run.approve(approval, false)); assertEquals(0, f.executions)
        assertEquals(AiToolResultStatus.REJECTED, f.requests.last().turns.single().result.status)
        assertFalse(f.run.approve(approval, true))
        f.reply(AiToolResponse("Public answer"))
        assertFalse(f.run.running); assertEquals(AiToolRunState.COMPLETED, f.events.last().state)
    }

    @Test fun cancelledAndDuplicateCallbacksCannotAdvanceANewTask() {
        val f = Fixture(); f.start(); f.reply(AiToolResponse("", f.call()))
        assertTrue(f.run.approve(f.events.last().approval!!, true)); assertEquals(1, f.executions)
        val late = f.deliver!!; val current = f.current!!
        f.run.stop(); assertFalse(current())
        f.start(); late(AiToolResult("call", AiToolResultStatus.SUCCESS, "Late public fixture"))
        assertEquals(2, f.requests.size)
        f.reply(AiToolResponse("Final public answer"))
        late(AiToolResult("call", AiToolResultStatus.SUCCESS, "Repeated public fixture"))
        assertEquals("Final public answer", f.events.last().message)
    }

    @Test fun unknownToolsExtraArgumentsAndRepeatedIdsFailClosed() {
        for (call in listOf(AiToolCall("call", "unknown", "{}"), AiToolCall("call", "read", "{\"unexpected\":true}"),
            AiToolCall("call", "read", "{\"file\":1}"), AiToolCall("call", "read", "{\"file\":\"x\",\"file\":\"y\"}"))) {
            val f = Fixture(); f.start(); f.reply(AiToolResponse("", call))
            assertEquals(AiToolRunFailure.INVALID_CALL, f.events.last().failure); assertEquals(0, f.executions)
        }
        val f = Fixture(); f.start(); f.reply(AiToolResponse("", f.call()))
        f.run.approve(f.events.last().approval!!, false)
        f.reply(AiToolResponse("", f.call()))
        assertEquals(AiToolRunFailure.INVALID_CALL, f.events.last().failure)
    }

    @Test fun modelNetworkFailureKeepsOnlyTheCategoryAndDoesNotRetry() {
        for (reason in listOf(AiNetworkFailure.AUTHENTICATION, AiNetworkFailure.REQUEST, AiNetworkFailure.TIMEOUT)) {
            val f = Fixture()
            f.start()
            f.reply(Result.failure(AiProviderError.Network("fixture detail", reason = reason)))
            assertEquals(AiToolRunState.FAILED, f.events.last().state)
            assertEquals(reason, f.events.last().networkFailure)
            assertTrue(f.events.last().message.isEmpty())
            assertEquals(1, f.requests.size)
            assertEquals(0, f.executions)
        }
    }

    @Test fun uncertainWritesStopWithoutRetryAndRevocationCancelsDispatch() {
        val f = Fixture(AiToolEffect.WRITE); f.start(); f.reply(AiToolResponse("", f.call()))
        f.run.approve(f.events.last().approval!!, true)
        f.deliver!!(AiToolResult("call", AiToolResultStatus.UNKNOWN, ""))
        assertEquals(1, f.requests.size); assertEquals(AiToolRunFailure.UNCERTAIN, f.events.last().failure)
        val revoked = Fixture(); revoked.start(); revoked.allowed = false
        revoked.reply(AiToolResponse("", revoked.call()))
        assertFalse(revoked.run.running); assertEquals(0, revoked.executions)
    }

    @Test fun stoppedWriteReportsOnlyGenericUncertaintyAndRevokesExecution() {
        val f = Fixture(AiToolEffect.WRITE)
        f.start()
        f.reply(AiToolResponse("", f.call()))
        assertEquals(AiTaskInterruption.STOPPED, f.run.interruption())
        assertTrue(f.run.approve(requireNotNull(f.events.last().approval), true))
        assertEquals(AiTaskInterruption.UNCERTAIN, f.run.interruption())
        f.run.stop()
        val stopped = f.events.last()
        assertEquals(AiToolRunState.STOPPED, stopped.state)
        assertEquals(AiToolRunFailure.UNCERTAIN, stopped.failure)
        assertNull(stopped.call)
        assertNull(stopped.result)
        assertFalse(requireNotNull(f.current).invoke())
        assertNull(f.run.interruption())
    }

    @Test fun deadlineReleasesTaskEvenWhenPolicyWasRevoked() {
        val f = Fixture(); f.start(); f.allowed = false; f.timeout!!()
        assertFalse(f.run.running)
    }

    @Test fun nineteenthWriteRemainsVisibleAndTheTwentiethRoundCanOnlyConclude() {
        val save = AiFileTools.definitions(emptyList()).single()
        fun write(id: Int) = AiToolResponse("", AiToolCall("save$id", save.name, """{"name":"report.txt","content":"public"}"""))
        for (extraCall in listOf(false, true)) {
            val f = Fixture()
            f.start(save)
            repeat(19) { index ->
                f.reply(write(index))
                assertTrue(f.run.approve(requireNotNull(f.events.last().approval), index == 18))
            }
            assertEquals(1, f.executions)
            val saved = AiToolResult("save18", AiToolResultStatus.SUCCESS, "Saved")
            requireNotNull(f.deliver).invoke(saved)
            assertEquals(20, f.requests.size)
            assertSame(saved, f.requests.last().turns.last().result)
            f.reply(if (extraCall) write(19) else AiToolResponse("Done"))
            if (extraCall) {
                assertEquals(AiToolRunFailure.ROUND_LIMIT, f.events.last().failure)
                assertNull(f.events.last().approval)
            } else assertEquals(AiToolRunState.COMPLETED, f.events.last().state)
            assertEquals(19, f.events.count { it.state == AiToolRunState.APPROVAL })
            assertEquals(1, f.events.count { it.result === saved })
            assertEquals(1, f.executions)
            assertEquals(20, f.requests.size)
            assertFalse(f.run.running)
        }
    }

    private class Fixture(effect: AiToolEffect = AiToolEffect.READ, post: (() -> Unit) -> Boolean = { it(); true }) {
        var allowed = true
        val events = mutableListOf<AiToolRunEvent>()
        val requests = mutableListOf<AiToolRequest>()
        var reply: (Result<AiToolResponse>) -> Unit = {}
        var deliver: ((AiToolResult) -> Unit)? = null
        var current: (() -> Boolean)? = null
        var timeout: (() -> Unit)? = null
        var executions = 0
        var executionHandle: AiRequestHandle? = null
        val definition = AiToolDefinition("files/read", "read", "Read", "Read public fixture",
            """{"type":"object","properties":{"file":{"type":"string","enum":["x"]}},"required":["file"],"additionalProperties":false}""",
            AiToolOrigin.FILE, effect)
        val run = AiToolRun(object : AiToolProvider {
            override fun request(request: AiToolRequest, completed: (Result<AiToolResponse>) -> Unit): AiRequestHandle {
                requests += request; reply = completed; return handle()
            }
        }, { allowed }, post, { _, callback -> timeout = callback; AutoCloseable {} }, events::add)
        fun call(id: String = "call") = AiToolCall(id, "read", """{"file":"x"}""")
        fun reply(value: AiToolResponse) = reply(Result.success(value))
        fun start(tool: AiToolDefinition = definition) {
            assertTrue(run.start(AiToolRequest("Public task", listOf(tool)), mapOf(tool.name to object : AiToolExecutor {
                override fun execute(call: AiToolCall, current: () -> Boolean, completed: (AiToolResult) -> Unit): AiRequestHandle {
                    assertTrue(current()); executions++; this@Fixture.current = current; deliver = completed
                    return executionHandle ?: handle()
                }
            })))
        }
        fun handle() = object : AiRequestHandle { override fun cancel() = Unit }
    }
}
