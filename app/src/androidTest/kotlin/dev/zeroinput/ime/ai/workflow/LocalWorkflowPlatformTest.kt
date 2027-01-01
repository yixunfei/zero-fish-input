package dev.zeroinput.ime.ai.workflow

import android.app.Activity
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ai.AiAssistantActivity
import dev.zeroinput.ime.ai.AiAssistantLauncherActivity
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport
import dev.zeroinput.userdata.AiConfiguration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
class LocalWorkflowPlatformTest {
    private val device = InstrumentationRegistry.getInstrumentation()
    private val target get() = device.targetContext
    private val graph get() = (target.applicationContext as ZeroInputApplication).graph
    private val automation by lazy { device.uiAutomation }
    private val owned = mutableListOf<Activity>()
    private val fixturePackage get() = device.context.packageName
    private var privacy: Pair<Boolean, Boolean>? = null

    @Before fun offlineAndExplicitlyOptedIn() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicLocalWorkflow") == "true")
        assertTrue(shell("dumpsys connectivity").contains("Active default network: none"))
        privacy = graph.settings.learningEnabled to graph.settings.incognitoMode
        onMain { graph.settings.learningEnabled = true; graph.settings.incognitoMode = false }
        control { graph.updateAiConfiguration(AiConfiguration(enabled = true), it) }
        shell("run-as $fixturePackage mkdir -p files/public-workflow")
        shell("run-as $fixturePackage rm -f files/public-workflow/reads files/public-workflow/writes")
        setMode("normal")
        assertEquals(0, count("reads"))
    }

    @After fun release() {
        val previous = privacy ?: return
        onMain {
            owned.asReversed().forEach { it.finish() }
            graph.settings.learningEnabled = previous.first
            graph.settings.incognitoMode = previous.second
        }
        control(graph::clearAiData)
    }

    @Test fun twoPublicCsvDocumentsUseTheSameTemplateAndSaveOnlyTheApprovedPreview() {
        val page = openWorkflow()
        val effectsBefore = modelCalls()
        val pss = mutableListOf(memory())
        listOf("fixture-a.csv" to """{"amount":21.75}""", "fixture-b.csv" to """{"amount":7.5}""").forEachIndexed { index, (csv, json) ->
            val plan = elapsed { review(page) }
            val select = elapsed { selectCsv(page, csv) }
            assertEquals(index, count("reads"))
            val run = elapsed { read(page, json) }
            assertEquals(index + 1, count("reads"))
            val destination = elapsed { selectDestination(page) }
            assertEquals(index, count("writes"))
            assertEquals("", readFixture(lastId()))
            assertEquals(json, onMain { page.result() })
            val save = elapsed {
                click(page, R.id.ai_workflow_write)
                status(page, R.string.ai_workflow_saved)
            }
            assertEquals(index + 1, count("writes"))
            assertEquals(json, readFixture(lastId()))
            pss.add(memory())
            report("zi_workflow_stages_ns", listOf(index, plan, select, run, destination, save, 2).joinToString(","))
        }
        assertEquals(effectsBefore, modelCalls())
        report("zi_workflow_effects", "${count("reads")},${count("writes")},0")
        report("zi_workflow_pss_kib", pss.joinToString(","))
        report("zi_workflow_fixture", listOf(PublicWorkflowDocuments.CSV_A, PublicWorkflowDocuments.CSV_B)
            .joinToString(",") { WorkflowDocuments.digest(it) })
    }

    @Test fun reviewingThirtyThreeDestinationsConsumesOnlyTheFinalApproval() {
        val page = openWorkflow()
        review(page)
        selectCsv(page, "fixture-a.csv")
        read(page, """{"amount":21.75}""")
        repeat(33) { selectDestination(page) }
        assertEquals(0, count("writes"))
        click(page, R.id.ai_workflow_write)
        status(page, R.string.ai_workflow_saved)
        assertEquals(1, count("writes"))
    }

    @Test fun oversizedEditLeavesDraftIntactAndShowsTheValidationError() {
        val page = openWorkflow()
        val columns = page.findViewById<EditText>(R.id.ai_workflow_columns)
        onMain {
            columns.setText("name:text")
            columns.append("a".repeat(2_049))
            assertEquals("name:text", columns.text.toString())
        }
        status(page, R.string.ai_workflow_invalid_template)
        assertEquals(0, count("reads"))
    }

    @Test fun editingRevokesAReadApprovalAndBadCsvNeverGetsAnOutput() {
        val page = openWorkflow()
        review(page)
        selectCsv(page, "fixture-a.csv")
        onMain {
            val columns = page.findViewById<EditText>(R.id.ai_workflow_columns)
            columns.append("\n")
            page.findViewById<View>(R.id.ai_workflow_read).performClick()
        }
        assertEquals(0, count("reads"))
        review(page)
        selectCsv(page, "invalid.csv")
        click(page, R.id.ai_workflow_read)
        status(page, R.string.ai_workflow_invalid_csv)
        assertEquals(1, count("reads"))
        assertEquals(0, count("writes"))
        assertTrue(onMain { page.result().isEmpty() })
    }

    @Test fun csvSizeEncodingAndAccessFailuresGiveDistinctFeedbackWithoutReplayingReads() {
        val page = openWorkflow()
        val cases = listOf(
            "empty" to R.string.ai_workflow_empty_csv,
            "too-large" to R.string.ai_workflow_large_csv,
            "invalid-encoding" to R.string.ai_workflow_csv_encoding,
            "unavailable" to R.string.ai_workflow_document_error,
        )
        try {
            cases.forEachIndexed { index, (mode, message) ->
                review(page)
                selectCsv(page, "fixture-a.csv")
                assertEquals(index, count("reads"))
                setMode(mode)
                click(page, R.id.ai_workflow_read)
                status(page, message)
                assertTrue(onMain { page.result().isEmpty() })
                assertEquals(index + 1, count("reads"))
                assertEquals(0, count("writes"))
                setMode("normal")
            }
        } finally { setMode("normal") }
    }

    @Test fun refusingNewDocumentDescriptorsDoesNotOverwriteOrReplay() {
        val page = openWorkflow()
        val expected = listOf(
            Triple("nonempty", R.string.ai_workflow_write_failed, PublicWorkflowDocuments.SENTINEL),
            Triple("pipe", R.string.ai_workflow_write_failed, ""),
            Triple("readonly", R.string.ai_workflow_uncertain, ""),
        )
        expected.forEachIndexed { index, (mode, expectedStatus, existingContents) ->
            setMode(mode)
            review(page)
            selectCsv(page, "fixture-a.csv")
            read(page, """{"amount":21.75}""")
            selectDestination(page)
            assertEquals(index, count("writes"))
            click(page, R.id.ai_workflow_write)
            status(page, expectedStatus)
            onMain { page.findViewById<View>(R.id.ai_workflow_write).performClick() }
            assertEquals(index + 1, count("writes"))
            assertEquals(existingContents, readFixture(lastId()))
        }
    }

    @Test fun changedDestinationTypeAfterReviewEndsTaskBeforeOpeningTheFile() {
        val page = openWorkflow()
        review(page)
        selectCsv(page, "fixture-a.csv")
        read(page, """{"amount":21.75}""")
        selectDestination(page)
        setMode("type-changed")
        click(page, R.id.ai_workflow_write)
        status(page, R.string.ai_workflow_document_error)
        assertEquals(0, count("writes"))
        assertEquals("", readFixture(lastId()))
    }

    @Test fun lockWhileThePickerIsOpenRevokesTheLateReturn() {
        val page = openWorkflow()
        review(page)
        click(page, R.id.ai_workflow_pick_read)
        awaitPicker()
        try {
            shell("input keyevent KEYCODE_SLEEP")
            await("Screen did not lock") { !target.getSystemService(PowerManager::class.java).isInteractive }
            await("Locked page retained template") { onMain { page.findViewById<EditText>(R.id.ai_workflow_steps).length() == 0 } }
        } finally {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
        }
        awaitPicker()
        openFixtureRoot("fixture-a.csv")
        tapLabel("fixture-a.csv")
        await("Task did not return to the editor") { onMain {
            page.hasWindowFocus() && page.findViewById<View>(R.id.ai_workflow_review).visibility == View.VISIBLE
        } }
        onMain { page.findViewById<View>(R.id.ai_workflow_read).performClick() }
        assertEquals(0, count("reads"))
        assertEquals(0, count("writes"))
    }

    private fun openWorkflow(): AiLocalWorkflowActivity {
        val workbench = open(AiAssistantActivity::class.java) {
            target.startActivity(Intent.makeMainActivity(ComponentName(target, AiAssistantLauncherActivity::class.java))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        val page = open(AiLocalWorkflowActivity::class.java) { click(workbench, UiR.id.ai_assistant_local_workflow) }
        ready(page, R.id.ai_workflow_review)
        return page
    }

    private fun review(page: Activity) {
        click(page, R.id.ai_workflow_template)
        click(page, R.id.ai_workflow_review)
        ready(page, R.id.ai_workflow_pick_read)
    }

    private fun selectCsv(page: Activity, source: String) {
        click(page, R.id.ai_workflow_pick_read)
        awaitPicker()
        openFixtureRoot(source)
        tapLabel(source)
        ready(page, R.id.ai_workflow_read)
    }

    private fun read(page: Activity, expected: String) {
        click(page, R.id.ai_workflow_read)
        ready(page, R.id.ai_workflow_pick_write)
        assertEquals(expected, onMain { page.result() })
    }

    private fun selectDestination(page: Activity) {
        click(page, R.id.ai_workflow_pick_write)
        awaitPicker()
        openFixtureRoot(PublicWorkflowDocuments.TITLE)
        tapLabel("Save")
        ready(page, R.id.ai_workflow_write)
    }

    private fun awaitPicker() = await("The system document picker did not open") {
        ClipboardDeviceTestSupport.publicDocumentPickerShown()
    }

    private fun openFixtureRoot(visibleLabel: String) {
        if (visibleLabel != PublicWorkflowDocuments.TITLE &&
            ClipboardDeviceTestSupport.publicDocumentPickerHasLabel(visibleLabel)) return
        if (!ClipboardDeviceTestSupport.publicDocumentPickerHasLabel(PublicWorkflowDocuments.TITLE)) {
            await("No picker navigation action") {
                ClipboardDeviceTestSupport.clickPublicDocumentPickerControl("Show roots", description = true)
            }
        }
        tapLabel(PublicWorkflowDocuments.TITLE)
    }

    private fun tapLabel(label: String) = await("Could not click public picker label $label") {
        ClipboardDeviceTestSupport.clickPublicDocumentPickerControl(label)
    }

    private fun ready(activity: Activity, id: Int) = await("Action $id did not become ready") {
        onMain {
            val view = activity.findViewById<View>(id)
            activity.hasWindowFocus() && view?.visibility == View.VISIBLE && view.isEnabled
        }
    }

    private fun click(activity: Activity, id: Int) {
        ready(activity, id)
        onMain {
            val view = activity.findViewById<View>(id)
            view.requestRectangleOnScreen(android.graphics.Rect(0, 0, view.width, view.height), true)
            assertTrue(view.performClick())
        }
    }

    private fun status(activity: Activity, text: Int) = await("Expected workflow status $text") {
        onMain {
            val status = activity.findViewById<TextView>(R.id.ai_workflow_status)
            status.isShown && status.text.toString() == activity.getString(text)
        }
    }

    private fun Activity.result() = findViewById<TextView>(R.id.ai_workflow_result).text.toString()
    private fun modelCalls() = (graph.aiExecutor as ThreadPoolExecutor).taskCount
    private fun memory() = Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss
    private fun elapsed(block: () -> Unit): Long {
        val start = SystemClock.elapsedRealtimeNanos()
        block()
        return SystemClock.elapsedRealtimeNanos() - start
    }
    private fun count(name: String) = readFixture(name).trim().toIntOrNull() ?: 0
    private fun lastId() = readFixture("last-id").also { check(Regex("created-[0-9]{3}\\.json").matches(it)) }
    private fun readFixture(name: String) = shell("run-as $fixturePackage cat files/public-workflow/$name")
    private fun setMode(mode: String) {
        val flags = listOf("nonempty", "pipe", "readonly", "type-changed", "empty", "too-large", "invalid-encoding", "unavailable")
        require(mode == "normal" || mode in flags)
        val paths = flags.joinToString(" ") { "files/public-workflow/$it.flag" }
        shell("run-as $fixturePackage rm -f $paths")
        if (mode != "normal") shell("run-as $fixturePackage touch files/public-workflow/$mode.flag")
    }

    private fun <T : Activity> open(type: Class<T>, launch: () -> Unit): T {
        val monitor = Instrumentation.ActivityMonitor(type.name, null, false)
        device.addMonitor(monitor)
        try {
            launch()
            val activity = checkNotNull(type.cast(monitor.waitForActivityWithTimeout(6_000)))
            owned += activity
            return activity
        } finally { device.removeMonitor(monitor) }
    }

    private fun control(action: ((Boolean) -> Unit) -> Unit) {
        val done = CountDownLatch(1)
        var succeeded = false
        action { succeeded = it; done.countDown() }
        assertTrue(done.await(8, TimeUnit.SECONDS))
        assertTrue(succeeded)
    }

    private fun await(message: String, predicate: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < end) {
            if (predicate()) return
            SystemClock.sleep(30)
        }
        assertTrue(message, predicate())
    }

    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        device.runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
        .bufferedReader().use { it.readText() }

    private fun report(key: String, value: String) = device.sendStatus(2, Bundle().apply { putString(key, value) })
}
