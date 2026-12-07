package dev.zeroinput.ime.ai.program

import android.app.Activity
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.TrafficStats
import android.os.Bundle
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ai.AiAssistantActivity
import dev.zeroinput.ime.ai.AiAssistantLauncherActivity
import dev.zeroinput.userdata.AiConfiguration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class AiLocalProgramPlatformTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val graph get() = (context.applicationContext as ZeroInputApplication).graph
    private val automation by lazy { instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES) }
    private val opened = mutableListOf<Activity>()
    private var previousPrivacy: Pair<Boolean, Boolean>? = null

    @Before fun useOnlyAnOptedInOfflineFixtureDevice() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicLocalProgram") == "true")
        assertOffline()
        previousPrivacy = graph.settings.learningEnabled to graph.settings.incognitoMode
        onMain {
            graph.settings.learningEnabled = true
            graph.settings.incognitoMode = false
        }
        control { callback -> graph.updateAiConfiguration(AiConfiguration(enabled = true), callback) }
    }

    @After fun releaseFixtureSettingsAndPages() {
        val privacy = previousPrivacy ?: return
        onMain {
            opened.asReversed().forEach { it.finish() }
            graph.settings.learningEnabled = privacy.first
            graph.settings.incognitoMode = privacy.second
        }
        control(graph::clearAiData)
    }

    @Test fun publicListProducesTheSameOfflineResultAndRecordsEffectsAndLatency() {
        val page = openFromDesktopWorkbench()
        automation.waitForIdle(150, 3_000)
        val executors = effectCounts()
        val network = traffic()
        val memoryAtOpen = pssKiB()
        repeat(20) { index ->
            val nanos = firstResultFrame(page)
            report("zi_program_run", "$index,$nanos")
        }
        measureMemory(page, memoryAtOpen)
        assertOffline()
        val delta = effectCounts().zip(executors) { after, before -> after - before }
        assertEquals(listOf(0L, 0L, 0L), delta)
        val networkDelta = traffic().zip(network) { after, before ->
            if (before < 0 || after < 0) -1L else after - before
        }
        assertTrue(networkDelta.all { it == 0L || it == -1L })
        report("zi_program_effects", (delta + networkDelta).joinToString(","))
        report("zi_program_fixture", listOf(AiLocalProgramExample.source, AiLocalProgramExample.parameters, EXPECTED)
            .joinToString(",") { sha256(it) })

        onMain {
            page.click(R.id.ai_local_validate)
            assertTrue(page.result().text.isNullOrEmpty())
        }
        await("Validation did not settle") { page.statusIs(R.string.ai_local_valid) }
    }

    @Test fun stoppingOrEditingDropsTheQueuedResultAndAnExplicitRetrySucceeds() {
        val page = openFromDesktopWorkbench()
        onMain {
            assertTrue(page.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertFalse(page.source().isSaveEnabled)
            assertFalse(page.source().onTextContextMenuItem(android.R.id.paste))
            assertFalse(page.source().onTextContextMenuItem(android.R.id.copy))
            val editorInfo = EditorInfo()
            page.source().onCreateInputConnection(editorInfo)
            assertTrue(editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
            page.click(R.id.ai_local_example)
            assertTrue(page.result().text.isNullOrEmpty())
            page.click(R.id.ai_local_run)
            page.click(R.id.ai_local_stop)
        }
        instrumentation.waitForIdleSync()
        await("Stopped result was published") { page.emptyResult() && page.statusIs(R.string.ai_local_stopped) }
        retryAfterCancellation(page)

        onMain {
            page.click(R.id.ai_local_run)
            page.source().setText("input.items")
        }
        instrumentation.waitForIdleSync()
        assertTrue(onMain { page.emptyResult() })
        retryAfterCancellation(page)
    }

    @Test fun lockingTheDeviceClearsThePreviewAndInputs() {
        val page = openFromDesktopWorkbench()
        runExample(page)
        try {
            shell("input keyevent KEYCODE_SLEEP")
            await("Device did not turn off") { !context.getSystemService(PowerManager::class.java).isInteractive }
            await("Screen off left a draft or preview") { page.empty() }
        } finally {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
        }
        await("Unlocked workspace did not resume") { page.hasWindowFocus() && page.view(R.id.ai_local_run).isEnabled }
        assertTrue(onMain { page.empty() })
    }

    @Test fun rotationClearsInputsAndCancelsPublication() {
        val page = openFromDesktopWorkbench()
        runExample(page)
        val newPage = watch(AiLocalProgramActivity::class.java) {
            page.click(R.id.ai_local_run)
            page.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        await("Recreated page did not resume") { newPage.hasWindowFocus() && newPage.view(R.id.ai_local_run).isEnabled }
        assertTrue(onMain { newPage.window.decorView.width > newPage.window.decorView.height })
        assertTrue(onMain { page.empty() && newPage.empty() })
        runExample(newPage)
    }

    @Test fun privacyChangeAndAiDataClearRevokeCurrentInputsAndExecution() {
        val page = openFromDesktopWorkbench()
        runExample(page)
        onMain {
            page.click(R.id.ai_local_run)
            graph.settings.incognitoMode = true
        }
        await("Incognito left an active workspace") { page.empty() && !page.view(R.id.ai_local_run).isEnabled }
        onMain { graph.settings.incognitoMode = false }
        await("Privacy setting did not refresh") { page.view(R.id.ai_local_run).isEnabled }
        runExample(page)
        control { callback ->
            onMain {
                page.click(R.id.ai_local_run)
                graph.clearAiData(callback)
            }
        }
        await("Cleared task published a result") { page.empty() && !page.view(R.id.ai_local_run).isEnabled }
    }

    @Test fun offlineChatStatusDistinguishesPrivacyRestrictionsFromTheAiSwitch() {
        val workbench = openAssistant()
        await("Offline local tools should be enabled") {
            workbench.view(UiR.id.ai_assistant_local_program).isEnabled &&
                !workbench.view(UiR.id.ai_assistant_send).isEnabled
        }
        onMain { graph.settings.incognitoMode = true }
        await("Privacy setting should disable local tools and chat") {
            containsText(workbench.window.decorView, workbench.getString(R.string.ai_assistant_restricted)) &&
                !workbench.view(UiR.id.ai_assistant_local_program).isEnabled &&
                !workbench.view(UiR.id.ai_assistant_send).isEnabled
        }
        onMain { graph.settings.incognitoMode = false }
        control { callback -> graph.updateAiConfiguration(AiConfiguration(), callback) }
        await("Master switch should have a distinct state") {
            containsText(workbench.window.decorView, workbench.getString(R.string.ai_assistant_disabled)) &&
                !workbench.view(UiR.id.ai_assistant_local_workflow).isEnabled
        }
    }

    private fun openAssistant(): AiAssistantActivity = watch(AiAssistantActivity::class.java) {
        val launcher = ComponentName(context, AiAssistantLauncherActivity::class.java)
        context.startActivity(Intent.makeMainActivity(launcher).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun openFromDesktopWorkbench(): AiLocalProgramActivity {
        val workbench = openAssistant()
        await("Offline workbench did not offer local programs") {
            workbench.hasWindowFocus() && workbench.findViewById<View>(UiR.id.ai_assistant_local_program)?.isEnabled == true
        }
        onMain {
            val root = workbench.window.decorView
            assertTrue(containsText(root, workbench.getString(UiR.string.ai_local_tools_available)))
            assertTrue(containsText(root, workbench.getString(R.string.ai_assistant_chat_offline)))
            assertFalse(workbench.view(UiR.id.ai_assistant_send).isEnabled)
        }
        val page = watch(AiLocalProgramActivity::class.java) {
            val button = workbench.view(UiR.id.ai_assistant_local_program)
            button.requestRectangleOnScreen(android.graphics.Rect(0, 0, button.width, button.height), true)
            workbench.click(UiR.id.ai_assistant_local_program)
        }
        await("Local program page did not receive focus") {
            page.hasWindowFocus() && page.view(R.id.ai_local_run).isEnabled
        }
        instrumentation.waitForIdleSync()
        assertTrue(onMain { page.empty() })
        return page
    }

    private fun containsText(view: View, label: String): Boolean {
        if (!view.isShown) return false
        if (view is TextView && view.text.toString() == label) return true
        return view is ViewGroup && (0 until view.childCount).any { containsText(view.getChildAt(it), label) }
    }

    private fun runExample(page: Activity) {
        instrumentation.waitForIdleSync()
        automation.waitForIdle(150, 3_000)
        onMain {
            page.click(R.id.ai_local_example)
            page.click(R.id.ai_local_run)
        }
        val visible = awaitCondition { page.result().visibility == View.VISIBLE && page.result().text.toString() == EXPECTED }
        assertTrue(publicRunState(page), visible)
    }

    private fun retryAfterCancellation(page: Activity) {
        onMain { page.click(R.id.ai_local_example); page.click(R.id.ai_local_run) }
        val completed = awaitCondition {
            if (page.statusIs(R.string.ai_local_busy)) page.click(R.id.ai_local_run)
            page.result().visibility == View.VISIBLE && page.result().text.toString() == EXPECTED
        }
        assertTrue(publicRunState(page), completed)
    }

    private fun firstResultFrame(page: Activity): Long {
        var start = 0L
        var elapsed = 0L
        val drawn = CountDownLatch(1)
        lateinit var view: TextView
        lateinit var listener: ViewTreeObserver.OnPreDrawListener
        onMain {
            page.click(R.id.ai_local_example)
            view = page.result()
            listener = ViewTreeObserver.OnPreDrawListener {
                if (drawn.count > 0 && view.visibility == View.VISIBLE && view.text.toString() == EXPECTED) {
                    elapsed = SystemClock.elapsedRealtimeNanos() - start
                    drawn.countDown()
                }
                true
            }
            view.viewTreeObserver.addOnPreDrawListener(listener)
            start = SystemClock.elapsedRealtimeNanos()
            page.click(R.id.ai_local_run)
        }
        try {
            val visible = drawn.await(3, TimeUnit.SECONDS)
            assertTrue(if (visible) "" else publicRunState(page), visible)
        } finally {
            onMain { view.viewTreeObserver.removeOnPreDrawListener(listener) }
        }
        return elapsed
    }

    private fun measureMemory(page: Activity, before: Int) {
        val sample = mutableListOf(before, pssKiB())
        repeat(10) {
            firstResultFrame(page)
            sample.add(pssKiB())
        }
        report("zi_program_pss_kib", sample.joinToString(","))
    }

    private fun effectCounts(): List<Long> =
        listOf(graph.aiExecutor, graph.aiDocumentExecutor, graph.deviceAgentExecutor)
            .map { (it as ThreadPoolExecutor).taskCount }

    private fun traffic() = listOf(TrafficStats.getUidRxBytes(Process.myUid()), TrafficStats.getUidTxBytes(Process.myUid()))
    private fun pssKiB() = Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss
    private fun assertOffline() {
        assertTrue("Expected no active default network",
            shell("dumpsys connectivity").lineSequence().any { it.trim() == "Active default network: none" })
    }

    private fun control(action: ((Boolean) -> Unit) -> Unit) {
        val done = CountDownLatch(1)
        var succeeded = false
        action { result -> succeeded = result; done.countDown() }
        assertTrue("AI fixture configuration timed out", done.await(6, TimeUnit.SECONDS))
        assertTrue("AI fixture configuration failed", succeeded)
    }

    private fun <T : Activity> watch(type: Class<T>, launch: () -> Unit): T {
        val monitor = Instrumentation.ActivityMonitor(type.name, null, false)
        instrumentation.addMonitor(monitor)
        try {
            onMain(launch)
            val activity = requireNotNull(type.cast(monitor.waitForActivityWithTimeout(6_000)))
            opened += activity
            return activity
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun Activity.view(id: Int): View = requireNotNull(findViewById(id))
    private fun Activity.click(id: Int) {
        val button = view(id)
        assertTrue(button.isEnabled)
        assertTrue(button.performClick())
    }
    private fun Activity.source(): EditText = findViewById(R.id.ai_local_source)
    private fun Activity.result(): TextView = findViewById(R.id.ai_local_result)
    private fun Activity.emptyResult() = result().text.isNullOrEmpty() && result().visibility != View.VISIBLE
    private fun Activity.empty() = emptyResult() && source().text.isEmpty() &&
        findViewById<EditText>(R.id.ai_local_parameters).text.isEmpty()
    private fun Activity.statusIs(label: Int) = findViewById<TextView>(R.id.ai_local_status).text.toString() == getString(label)
    private fun publicRunState(page: Activity) = onMain {
        "Result did not settle. Focus=${page.hasWindowFocus()}, ready=${page.view(R.id.ai_local_run).isEnabled}, " +
            "inputChars=${page.source().length()}, status=${page.findViewById<TextView>(R.id.ai_local_status).text}"
    }

    private fun await(message: String, condition: () -> Boolean) {
        assertTrue(message, awaitCondition(condition))
    }

    private fun awaitCondition(condition: () -> Boolean): Boolean {
        val until = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < until) {
            if (onMain(condition)) return true
            SystemClock.sleep(20)
        }
        return onMain(condition)
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return requireNotNull(result).getOrThrow()
    }

    private fun report(key: String, value: String) = instrumentation.sendStatus(2, Bundle().apply { putString(key, value) })

    private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private companion object {
        const val EXPECTED = """[{"name":"Clips","total":3.75},{"name":"Notebook","total":9},{"name":"Pencil","total":9}]"""
    }
}
