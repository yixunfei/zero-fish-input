package dev.zeroinput.ime.ai

import android.app.Application
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import dev.zeroinput.ai.api.*
import dev.zeroinput.userdata.AiConfiguration
import dev.zeroinput.userdata.AiProviderProfile
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class AiTaskRuntimeTest {
    @Test fun declinedServicePreservesTheLastAnswerUntilItsOriginalExpiry() = fixture(rejectService = true) { runtime, provider, _, app ->
        val observer = Observer()
        runtime.attach("owner", observer)
        assertTrue(start(runtime, "owner"))
        drain()
        provider.reply(Result.success(AiToolResponse("Public response")))
        drain()
        val saved = runtime.events
        assertEquals(AiToolRunState.COMPLETED, saved.last().state)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))
        val manager = shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
        for (enabled in listOf(false, true)) {
            manager.setNotificationsEnabled(enabled)
            assertFalse(start(runtime, "owner", background = true))
            assertEquals(1, observer.starts)
            assertEquals(saved, runtime.events)
            assertFalse(runtime.running)
            assertNull(runtime.snapshot)
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        assertTrue(runtime.events.isEmpty())
        assertEquals(1, provider.requests)
    }

    @Test fun acceptingABackgroundTaskResetsTheTimelineBeforeTheFirstSynchronousEvent() = fixture { runtime, _, _, _ ->
        val observer = Observer()
        runtime.attach("owner", observer)
        assertTrue(start(runtime, "owner", background = true))
        assertEquals(1, observer.starts)
        assertEquals(listOf(AiToolRunState.THINKING), observer.timeline)
    }

    @Test fun disablingNotificationsCancelsAnOutstandingBackgroundRequestWithoutWaitingForItsResponse() = fixture { runtime, provider, _, app ->
        runtime.attach("owner", Observer())
        assertTrue(start(runtime, "owner", background = true))
        val token = shadowOf(app).nextStartedService.getStringExtra(AiRunNotifications.TOKEN)!!
        runtime.serviceStarted(token); drain(); runtime.leave("owner", false)
        shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).setNotificationsEnabled(false)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertFalse(runtime.running); assertTrue(runtime.events.isEmpty()); assertEquals(1, provider.cancellations)
        provider.reply(Result.success(AiToolResponse("Late public response"))); drain()
        assertTrue(runtime.events.isEmpty())
    }
    @Test fun defaultTaskStopsOnLeavingAndLateModelCallbacksCannotRestoreIt() = fixture { runtime, provider, _, _ ->
        val observer = Observer(); runtime.attach("first", observer)
        assertTrue(start(runtime, "first")); drain()
        runtime.leave("first", false); drain()
        assertFalse(runtime.running); assertNull(runtime.snapshot)
        provider.reply(Result.success(AiToolResponse("Late public response"))); drain()
        assertTrue(runtime.events.isEmpty())
    }
    @Test fun backgroundApprovalWaitsForCurrentForegroundOwnerAndOldOwnersCannotDetachIt() = fixture { runtime, provider, _, app ->
        val observer = Observer(); runtime.attach("first", observer)
        assertTrue(start(runtime, "first", background = true))
        val token = shadowOf(app).nextStartedService.getStringExtra(AiRunNotifications.TOKEN)!!
        assertEquals(0, provider.requests)
        assertTrue(runtime.serviceStarted(token)); drain(); assertEquals(1, provider.requests)
        runtime.leave("first", false)
        provider.reply(Result.success(AiToolResponse("", AiToolCall("call", "files_read", """{"file":"file1","offset":0,"length":4}""")))); drain()
        val approval = runtime.events.last().approval!!
        assertFalse(runtime.approve("first", approval, true))
        runtime.attach("replacement", observer); runtime.destroy("first")
        val snapshot = checkNotNull(runtime.snapshot)
        assertEquals("file1: Public.txt", snapshot.labels["file1"])
        for (protocol in AiProtocol.entries) {
            val body = AiToolProtocol.encode(snapshot.request, "fixture", protocol)
            assertTrue(body.contains("file1"))
            assertFalse(body.contains("Public.txt"))
        }
        assertTrue(runtime.approve("replacement", approval, false)); drain()
        assertEquals(2, provider.requests)
        runtime.stop("stale-public-token"); assertTrue(runtime.running)
        runtime.stop(token); drain(); assertFalse(runtime.running)
    }
    @Test fun timeoutRevocationAndServiceLossClearStateWithoutRestart() = fixture { runtime, provider, data, app ->
        val observer = Observer(); runtime.attach("owner", observer)
        assertTrue(start(runtime, "owner", background = true))
        val token = shadowOf(app).nextStartedService.getStringExtra(AiRunNotifications.TOKEN)!!
        runtime.serviceStarted(token); drain(); runtime.leave("owner", false)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(121))
        assertFalse(runtime.running); assertFalse(runtime.validOpen(token)); assertTrue(runtime.events.isEmpty())
        runtime.attach("owner", observer); assertTrue(start(runtime, "owner")); drain()
        data.invalidate(); provider.reply(Result.success(AiToolResponse("Expired public response"))); drain()
        assertFalse(runtime.running); assertTrue(runtime.events.isEmpty())
        runtime.attach("owner", observer); assertTrue(start(runtime, "owner", background = true))
        val next = shadowOf(app).nextStartedService.getStringExtra(AiRunNotifications.TOKEN)!!
        runtime.serviceStarted(next); runtime.serviceLost(next); drain()
        assertFalse(runtime.running); assertTrue(runtime.events.isEmpty())
    }
    @Test fun backgroundNeedsNotificationsAndRejectsSaveAs() = fixture { runtime, _, _, _ ->
        runtime.attach("owner", Observer())
        assertFalse(runtime.start("owner", request(), executors(), emptyMap(), "Public model", null, false, true))
        assertFalse(runtime.start("owner", AiToolRequest("Public", AiFileTools.definitions(emptyList())),
            mapOf(AiFileTools.SAVE to Executor), emptyMap(), "Public model", null, true, true))
        assertFalse(runtime.running)
    }
    @Test fun foregroundDeadlineKeepsOnlyGenericUncertainWriteFeedback() = checkWriteFeedback { _ ->
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(301))
    }
    @Test fun stoppedWriteIsUncertainWhenTheOwnerSavesStateAndRevokesBeforeTerminalDelivery() = checkWriteFeedback { runtime ->
        runtime.stop()
        assertEquals(AiTaskInterruption.UNCERTAIN, runtime.foregroundInterruption("owner"))
        assertNull(runtime.foregroundInterruption("other"))
        runtime.revoke()
        drain()
    }
    @Test fun terminalDeliveryAfterTheDeadlineReportsTheWriteOnce() = checkWriteFeedback { runtime ->
        runtime.stop()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofSeconds(301))
        drain()
    }
    private fun checkWriteFeedback(end: (AiTaskRuntime) -> Unit) = fixture { runtime, provider, _, _ ->
        val observer = Observer()
        runtime.attach("owner", observer)
        val executors = mapOf(AiFileTools.SAVE to object : AiToolExecutor {
            override fun execute(call: AiToolCall, current: () -> Boolean, completed: (AiToolResult) -> Unit) =
                object : AiRequestHandle { override fun cancel() = Unit }
        })
        val request = AiToolRequest("Public fixture", AiFileTools.definitions(emptyList()))
        assertTrue(runtime.start("owner", request, executors, emptyMap(), "Public model", null, false, false))
        drain()
        provider.reply(Result.success(AiToolResponse("", AiToolCall("save", AiFileTools.SAVE,
            """{"name":"Public.txt","content":"Public output"}"""))))
        drain()
        assertTrue(runtime.approve("owner", checkNotNull(runtime.events.last().approval), true))
        drain()
        end(runtime)
        assertEquals(AiTaskInterruption.UNCERTAIN, observer.interruption)
        assertEquals(1, observer.interruptions)
        assertEquals(1, provider.requests)
        assertFalse(runtime.running)
        assertNull(runtime.snapshot)
        assertTrue(runtime.events.isEmpty())
    }
    private fun start(runtime: AiTaskRuntime, owner: String, background: Boolean = false) =
        runtime.start(owner, request(), executors(), mapOf("file1" to "file1: Public.txt"), "Public model", null, background, background)
    private fun request() = AiToolRequest("Public task", AiFileTools.definitions(listOf("file1")).filter { it.name == AiFileTools.READ })
    private fun executors() = mapOf(AiFileTools.READ to Executor)
    private fun drain() = shadowOf(Looper.getMainLooper()).idle()
    private fun fixture(rejectService: Boolean = false, test: (AiTaskRuntime, Provider, AiDataGeneration, Application) -> Unit) {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val profile = AiProviderProfile("fixture", "Public", "https://example.test/v1", "public-key", listOf("public-model"), "public-model")
        val config = AiConfiguration(enabled = true, networkAllowed = true, providers = listOf(profile), selectedProviderId = profile.id)
        val provider = Provider(); val data = AiDataGeneration()
        val context = if (!rejectService) app else object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName = throw IllegalStateException()
        }
        val runtime = AiTaskRuntime(context, { config }, { true }, data, AiDataGeneration(), provider)
        try { test(runtime, provider, data, app) } finally { runtime.close(); drain() }
    }
    private class Observer : AiTaskObserver {
        var interruption: AiTaskInterruption? = null
        var interruptions = 0
        var starts = 0
        val timeline = mutableListOf<AiToolRunState>()
        override fun started() { starts++; timeline.clear() }
        override fun event(value: AiToolRunEvent) { timeline += value.state }
        override fun cleared(interruption: AiTaskInterruption?) {
            this.interruption = interruption
            if (interruption != null) interruptions++
        }
    }
    private class Provider : AiToolProvider {
        var requests = 0; var cancellations = 0; lateinit var reply: (Result<AiToolResponse>) -> Unit
        override fun request(request: AiToolRequest, completed: (Result<AiToolResponse>) -> Unit): AiRequestHandle {
            requests++; reply = completed; return object : AiRequestHandle { override fun cancel() { cancellations++ } }
        }
    }
    private object Executor : AiToolExecutor {
        override fun execute(call: AiToolCall, current: () -> Boolean, completed: (AiToolResult) -> Unit): AiRequestHandle = error("No unapproved execution")
    }
}
