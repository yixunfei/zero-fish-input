package dev.zeroinput.ime

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.TrafficStats
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ai.api.AiRequestHandle
import dev.zeroinput.ai.api.AiToolCall
import dev.zeroinput.ai.api.AiToolExecutor
import dev.zeroinput.ai.api.AiToolProvider
import dev.zeroinput.ai.api.AiToolRequest
import dev.zeroinput.ai.api.AiToolResponse
import dev.zeroinput.ai.api.AiToolResult
import dev.zeroinput.ime.ai.AiDataGeneration
import dev.zeroinput.ime.ai.AiFileTools
import dev.zeroinput.ime.ai.AiRunNotifications
import dev.zeroinput.ime.ai.AiTaskInterruption
import dev.zeroinput.ime.ai.AiTaskObserver
import dev.zeroinput.ime.ai.AiTaskRuntime
import dev.zeroinput.ime.ai.AiToolRunEvent
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport
import dev.zeroinput.ime.clipboardguard.ClipboardGuardOptions
import dev.zeroinput.ime.clipboardguard.ClipboardGuardStatus
import dev.zeroinput.ime.testing.InputFixtureActivity
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.userdata.AiConfiguration
import dev.zeroinput.userdata.AiProviderProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 37)
class P1BackgroundBenchmarkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val graph get() = (context.applicationContext as ZeroInputApplication).graph
    private val device get() = ClipboardDeviceTestSupport

    @Before
    fun requireIsolatedFixture() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicP1Closeout") == "true")
        assertTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertTrue("The fixture must be offline", device.shell("dumpsys connectivity").lineSequence()
            .any { it.trim() == "Active default network: none" })
        assertTrue(Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .isNullOrEmpty())
        assertEquals(ClipboardGuardOptions(), graph.clipboardGuardPreferences.options)
    }

    @Test
    fun idleAfterPublicKeyboardUse() = withFixtureIme {
        ActivityScenario.launch(InputFixtureActivity::class.java).use { scenario ->
            lateinit var activity: InputFixtureActivity
            scenario.onActivity { activity = it }
            device.showFixtureKeyboard(activity)
            device.onMain {
                val panel = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
                    .filterIsInstance<ZeroInputView>().single { it.isShown }
                panel.onKeyboardAction(KeyboardAction.LiteralText("public fixture"))
            }
            scenario.onActivity { assertEquals("public fixture", it.editor.text.toString()) }
        }
        observe("after_public_keyboard_use")
    }

    @Test
    fun clipboardListenerAlone() = withFixtureIme {
        val preferences = graph.clipboardGuardPreferences
        try {
            device.onMain { preferences.options = ClipboardGuardOptions(listening = true) }
            ActivityScenario.launch(InputFixtureActivity::class.java).use { scenario ->
                lateinit var activity: InputFixtureActivity
                scenario.onActivity { activity = it }
                device.showFixtureKeyboard(activity)
            }
            device.await("The actual clipboard listener must be active") { clipboardWaiting() }
            observe("clipboard_listener")
            assertTrue(clipboardWaiting())
        } finally {
            device.onMain { preferences.options = ClipboardGuardOptions() }
            device.flushGuardPreferences()
        }
    }

    @Test
    fun approvedBackgroundRuntimeWithOfflineProvider() {
        assertTrue(context.getSystemService(NotificationManager::class.java).areNotificationsEnabled())
        val requests = AtomicInteger()
        val cancellations = AtomicInteger()
        val profile = AiProviderProfile("public-fixture", "Public fixture", "https://example.test/v1",
            "synthetic-key", listOf("public-model"), "public-model")
        val config = AiConfiguration(enabled = true, networkAllowed = true, providers = listOf(profile),
            selectedProviderId = profile.id)
        val service = OfflineServiceBoundary(context)
        val tools = AiFileTools.definitions(listOf("file1")).filter { it.name == AiFileTools.READ }
        val executor = object : AiToolExecutor {
            override fun execute(call: AiToolCall, current: () -> Boolean, completed: (AiToolResult) -> Unit) =
                error("The offline fixture must never execute a tool")
        }
        val provider = object : AiToolProvider {
            override fun request(request: AiToolRequest, completed: (Result<AiToolResponse>) -> Unit): AiRequestHandle {
                requests.incrementAndGet()
                return object : AiRequestHandle { override fun cancel() { cancellations.incrementAndGet() } }
            }
        }
        lateinit var runtime: AiTaskRuntime
        device.onMain { runtime = AiTaskRuntime(service, { config }, { true }, AiDataGeneration(), AiDataGeneration(), provider) }
        try {
            val owner = "public-fixture"
            device.onMain {
                runtime.attach(owner, object : AiTaskObserver {
                    override fun event(value: AiToolRunEvent) = Unit
                    override fun cleared(interruption: AiTaskInterruption?) = Unit
                })
                assertTrue(runtime.start(owner, AiToolRequest("Public fixture", tools), mapOf(AiFileTools.READ to executor), emptyMap(),
                    "public-model", null, notifications = true, background = true))
                assertEquals(0, requests.get())
                assertTrue(runtime.serviceStarted(checkNotNull(service.token)))
                runtime.leave(owner, false)
            }
            device.await("The approved runtime must start exactly one fixture request") { requests.get() == 1 }
            observe("approved_background_offline_provider")
            device.onMain {
                assertTrue(runtime.running)
                runtime.serviceLost(service.token)
                assertFalse(runtime.running)
            }
            observe("after_background_revocation", duration = 10_000)
            assertEquals(1, requests.get())
            assertEquals(1, cancellations.get())
        } finally {
            device.onMain { runtime.close() }
        }
    }

    private fun clipboardWaiting() = graph.clipboardGuard.state.status == ClipboardGuardStatus.WAITING

    private fun withFixtureIme(block: () -> Unit) {
        val service = ComponentName(context, ZeroInputService::class.java).flattenToShortString()
        val previous = device.shell("settings get secure default_input_method").trim()
        val wasEnabled = device.shell("ime list -s").lineSequence().any { it.trim() == service }
        assertTrue(previous.matches(Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_.]+")))
        try {
            device.shell("ime enable $service")
            device.shell("ime set $service")
            assertEquals(service, device.shell("settings get secure default_input_method").trim())
            block()
        } finally {
            device.shell("ime set $previous")
            if (!wasEnabled) device.shell("ime disable $service")
        }
    }

    private fun observe(name: String, duration: Long = 26_000) {
        SystemClock.sleep(5_000)
        val threadsBefore = threadCount()
        val bytes = uidBytes()
        val start = SystemClock.elapsedRealtime()
        val cpu = Process.getElapsedCpuTime()
        SystemClock.sleep(duration)
        val cpuMs = Process.getElapsedCpuTime() - cpu
        val elapsedMs = SystemClock.elapsedRealtime() - start
        val endBytes = uidBytes()
        val threadsAfter = threadCount()
        val network = if (bytes == null || endBytes == null) "unavailable" else (endBytes - bytes).toString()
        instrumentation.sendStatus(2, Bundle().apply {
            putString("p1_measurement", "$name,$elapsedMs,$cpuMs,$threadsBefore,$threadsAfter,$network")
        })
    }

    private fun uidBytes(): Long? {
        val received = TrafficStats.getUidRxBytes(Process.myUid())
        val sent = TrafficStats.getUidTxBytes(Process.myUid())
        return if (received < 0 || sent < 0) null else received + sent
    }

    private fun threadCount() = File("/proc/self/status").useLines { lines ->
        lines.first { it.startsWith("Threads:") }.substringAfter(':').trim().toInt()
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    // The offline provider stays pending without opening a socket. This adapter
    // acknowledges the foreground-service handshake without starting a second runtime.
    private class OfflineServiceBoundary(base: Context) : ContextWrapper(base) {
        var token: String? = null
            private set

        override fun startForegroundService(service: Intent): ComponentName? {
            token = checkNotNull(service.getStringExtra(AiRunNotifications.TOKEN))
            return service.component
        }

        override fun stopService(name: Intent): Boolean = true
    }
}
