package dev.zeroinput.ime.localmodel

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ai.AiAssistantActivity
import dev.zeroinput.ime.testing.DeviceTouch
import dev.zeroinput.ime.testing.InputFixtureActivity
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.userdata.AiConfiguration
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class LocalModelUiPlatformTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val graph get() = (context.applicationContext as ZeroInputApplication).graph

    @Test fun offlineAssistantOffersLocalModelWithNoRemoteSetup() = withPublicModel {
        val assistant = instrumentActivity(AiAssistantActivity::class.java)
        try {
            selectLocalModel()
            val send = assistant.findViewById<View>(UiR.id.ai_assistant_send)
            await(15_000) { send.isEnabled && assistant.hasWindowFocus() }
            onMain {
                assistant.findViewById<EditText>(UiR.id.ai_assistant_prompt).setText("What is the capital of France?")
                assertTrue(send.isEnabled && send.performClick())
            }
            await(100_000) {
                assistant.findViewById<TextView>(UiR.id.ai_assistant_result).text.contains("Paris", ignoreCase = true)
            }
            onMain { assistant.findViewById<EditText>(UiR.id.ai_assistant_prompt).setText("Public draft to clear") }
            clickView("selected on-device model") {
                it.contentDescription == it.context.getString(UiR.string.ai_switch_named_model, "Qwen3-0.6B")
            }
            click(UiR.string.ai_remote_mode)
            await(15_000) { assistant.findViewById<EditText>(UiR.id.ai_assistant_prompt).text.isEmpty() }
        } finally { onMain { assistant.finish() } }
    }

    @Test fun stoppingAnActiveLocalAnswerClearsOutputAndReleasesTheModel() = withPublicModel {
        val model = checkNotNull(graph.localModels.store.acquire("qwen3-0-6b") { false }).use {
            val file = it.files.single()
            "/${checkNotNull(file.parentFile).name}/${file.name}"
        }
        val assistant = instrumentActivity(AiAssistantActivity::class.java)
        try {
            selectLocalModel()
            val prompt = assistant.findViewById<EditText>(UiR.id.ai_assistant_prompt)
            val send = assistant.findViewById<View>(UiR.id.ai_assistant_send)
            val stop = assistant.findViewById<View>(UiR.id.ai_assistant_stop)
            val result = assistant.findViewById<TextView>(UiR.id.ai_assistant_result)
            await(15_000) { send.isEnabled && assistant.hasWindowFocus() }
            onMain {
                prompt.setText("Write a numbered list of 100 common animals, with one sentence about each.")
                assertTrue(send.isEnabled && send.performClick())
            }
            awaitModelMapping(model, mapped = true)
            val stoppedAt = onMain {
                val time = SystemClock.elapsedRealtime()
                assertTrue(stop.isEnabled && stop.performClick())
                assertTrue(result.text.isEmpty())
                time
            }
            awaitModelMapping(model, mapped = false)
            instrumentation.waitForIdleSync()
            instrumentation.sendStatus(0, Bundle().apply {
                putLong("local_cancel_release_ms", SystemClock.elapsedRealtime() - stoppedAt)
            })
            awaitLocalWorkerRelease()
            onMain {
                assertTrue(result.text.isEmpty() && !stop.isEnabled)
                prompt.setText("What is the capital of France?")
                assertTrue(send.isEnabled && send.performClick())
                assertTrue("The follow-up request must actually start", stop.isEnabled)
            }
            await(25_000) { !stop.isEnabled }
            onMain { assertTrue("The follow-up request must return the expected answer", result.text.contains("Paris", ignoreCase = true)) }
        } finally { onMain { assistant.finish() } }
    }

    @Test fun offlineKeyboardInsertsOnlyAfterExplicitConfirmation() = withPublicModel {
        val original = shell("settings get secure default_input_method").trim()
        val ime = "${context.packageName}/dev.zeroinput.ime.ZeroInputService"
        shell("ime enable $ime")
        check("selected" in shell("ime set $ime"))
        val editor = instrumentActivity(InputFixtureActivity::class.java, ordinaryEditor = true)
        try {
            await(15_000) { editor.hasWindowFocus() && editor.getSystemService(InputMethodManager::class.java).isActive(editor.editor) }
            clickView("open keyboard AI") { it.contentDescription == it.context.getString(UiR.string.ai_open) }
            await(15_000) { views().filterIsInstance<ZeroInputView>().singleOrNull()?.isAiEditing == true }
            selectLocalModel()
            await(15_000) {
                keyboard().isAiEditing && keyboard().findViewById<View>(UiR.id.ai_model_button).let {
                    it.contentDescription == it.context.getString(UiR.string.ai_switch_named_model, "Qwen3-0.6B")
                }
            }
            graph.engineExecutor.submit {}.get(15, TimeUnit.SECONDS)
            instrumentation.waitForIdleSync()
            onMain { keyboard().onAiDraftChanged(KeyboardAction.LiteralText("What is the capital of France?")) }
            await(15_000) {
                walk(keyboard()).filterIsInstance<TextView>().firstOrNull {
                    it.isEnabled && it.text == it.context.getString(UiR.string.ai_submit)
                }?.performClick() == true
            }
            await(100_000) {
                val result = keyboard().findViewById<TextView>(UiR.id.ai_result_text)
                result?.text?.contains("Paris", ignoreCase = true) == true
            }
            onMain { assertTrue(editor.editor.text.isEmpty()) }
            await(15_000) { keyboard().findViewById<View>(UiR.id.ai_insert_result)?.isEnabled == true }
            onMain { assertTrue(keyboard().findViewById<View>(UiR.id.ai_insert_result).performClick()) }
            await(15_000) { editor.editor.text.contains("Paris", ignoreCase = true) }
        } finally {
            onMain { editor.finish() }
            if (original.matches(Regex("[A-Za-z0-9._]+/[A-Za-z0-9._]+"))) shell("ime set $original")
        }
    }

    @Test fun settingsRemoveModelWhileAnExistingReaderKeepsItsLease() = withPublicModel {
        val id = "qwen3-0-6b"
        val lease = checkNotNull(graph.localModels.store.acquire(id) { false })
        val files = lease.files
        lease.use {
            ActivityScenario.launch(LocalModelSettingsActivity::class.java).use {
                clickView("remove installed Qwen") {
                    it.contentDescription == it.context.getString(R.string.local_model_remove_named, "Qwen3-0.6B")
                }
                clickView("confirm model removal") {
                    it is TextView && it.contentDescription == null && it.text == it.context.getString(R.string.local_model_remove)
                }
                await(15_000) { !graph.localModels.isInstalled(id) }
                assertTrue(files.all { it.isFile })
                assertTrue(graph.localModels.store.acquire(id) { false } == null)
            }
        }
        assertTrue(files.none { it.exists() })
    }

    @Test fun firstMicrophonePermissionRequiresANewHold() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicLocalSpeechUiProbe") == "true")
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_DENIED)
        val release = LocalModelCatalog.entries.single { it.release.id == LocalModelCatalog.DICTATION_ID }.release
        check(graph.localModels.store.installed(release.id) == null)
        val previous = graph.settings.localDictationEnabled
        val originalIme = shell("settings get secure default_input_method").trim()
        val ime = "${context.packageName}/dev.zeroinput.ime.ZeroInputService"
        val fixtures = context.noBackupFilesDir.resolve("local-model-cpu-probe")
        try {
            graph.localModels.store.install(release, { fixtures.resolve(it.name).inputStream() }, {}, { false }, {})
            graph.localModels.refresh()
            onMain { graph.settings.localDictationEnabled = true }
            shell("ime enable $ime")
            check("selected" in shell("ime set $ime"))
            val editor = instrumentActivity(InputFixtureActivity::class.java, ordinaryEditor = true)
            try { verifyPermissionAndRecording(editor) } finally { onMain { editor.finish() } }
        } finally {
            onMain { graph.settings.localDictationEnabled = previous }
            graph.localModels.store.remove(release.id)
            graph.localModels.refresh()
            if (originalIme.matches(Regex("[A-Za-z0-9._]+/[A-Za-z0-9._]+"))) shell("ime set $originalIme")
        }
    }

    private fun verifyPermissionAndRecording(editor: InputFixtureActivity) {
        fun microphone() = views().firstOrNull { it.contentDescription == it.context.getString(UiR.string.dictation_hold) }
        await(15_000) { editor.hasWindowFocus() && microphone() != null }
        DeviceTouch.tapVisible { checkNotNull(microphone()) }
        instrumentation.sendStatus(0, Bundle().apply { putInt("dictation_permission_prompt", 1) })
        await(30_000) { context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
        await(15_000) { editor.hasWindowFocus() && microphone() != null }
        SystemClock.sleep(500)
        val position = onMain {
            assertTrue(editor.editor.text.isEmpty())
            val button = checkNotNull(microphone())
            val origin = IntArray(2).also(button::getLocationOnScreen)
            "${origin[0] + button.width / 2},${origin[1] + button.height / 2}"
        }
        if (InstrumentationRegistry.getArguments().getString("publicLocalSpeechInjection") == "true") {
            instrumentation.sendStatus(0, Bundle().apply { putString("dictation_touch", position) })
            await(60_000) { editor.editor.text.toString() == "开放时间早上9点至下午5点。" }
        }
    }

    private fun withPublicModel(work: () -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicLocalModelUiProbe") == "true")
        check("Active default network: none" in shell("dumpsys connectivity")) { "Test requires offline emulator" }
        val config = graph.aiConfiguration.read()
        check(!config.enabled && !config.saveConversations && !config.hasActiveKey()) { "Use a disposable installation" }
        val priorLocal = graph.settings.localAiEnabled
        val priorIncognito = graph.settings.incognitoMode
        val priorLearning = graph.settings.learningEnabled
        val release = LocalModelCatalog.entries.single { it.release.id == "qwen3-0-6b" }.release
        val model = context.noBackupFilesDir.resolve("local-model-cpu-probe/${release.files.single().name}")
        check(graph.localModels.store.installed(release.id) == null)
        try {
            graph.localModels.store.install(release, { model.inputStream() }, { GgufMetadata.verify(it, "qwen3") }, { false }, {})
            graph.localModels.refresh()
            onMain { graph.settings.localAiEnabled = true; graph.settings.incognitoMode = false; graph.settings.learningEnabled = true }
            save(AiConfiguration(enabled = true))
            await(15_000) { graph.localModels.isInstalled(release.id) }
            work()
        } finally {
            save(config)
            onMain {
                graph.settings.localAiEnabled = priorLocal
                graph.settings.incognitoMode = priorIncognito
                graph.settings.learningEnabled = priorLearning
            }
            graph.localModels.store.remove(release.id)
            graph.localModels.refresh()
        }
    }

    private fun selectLocalModel() {
        click(UiR.string.ai_switch_model)
        click(UiR.string.ai_local_mode)
        click(UiR.string.ai_local_choose_model)
        clickView("Qwen3-0.6B menu item") { it is TextView && it.text == "Qwen3-0.6B" }
    }

    private fun save(config: AiConfiguration) {
        val done = CountDownLatch(1)
        var saved = false
        graph.updateAiConfiguration(config) { saved = it; done.countDown() }
        assertTrue(done.await(15, TimeUnit.SECONDS) && saved)
    }

    private fun <T : android.app.Activity> instrumentActivity(type: Class<T>, ordinaryEditor: Boolean = false): T =
        checkNotNull(type.cast(instrumentation.startActivitySync(Intent(context, type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("ordinary_fixture", ordinaryEditor))))

    private fun keyboard() = views().filterIsInstance<ZeroInputView>().single()

    private fun click(label: Int) = clickView(context.resources.getResourceEntryName(label)) {
        it is TextView && it.text == it.context.getString(label)
    }

    private fun clickView(name: String, match: (View) -> Boolean) {
        fun find() = views().firstOrNull { it.isEnabled && match(it) }
        await(15_000) { find() != null }
        DeviceTouch.tap { checkNotNull(find()) { "Control disappeared before touch: $name" } }
    }

    private fun views(): Sequence<View> = WindowInspector.getGlobalWindowViews().asReversed().asSequence().flatMap(::walk)

    private fun walk(view: View): Sequence<View> = sequence {
        if (!view.isShown) return@sequence
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(walk(view.getChildAt(index)))
    }

    private fun await(timeoutMs: Long, predicate: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (!onMain(predicate)) {
            check(SystemClock.elapsedRealtime() < end) { "Timed out waiting for the offline model interface" }
            SystemClock.sleep(80)
        }
    }

    private fun awaitModelMapping(pathSuffix: String, mapped: Boolean) {
        // The version directory and filename identify the mapping across Android data path aliases.
        val end = SystemClock.elapsedRealtime() + if (mapped) 25_000 else 10_000
        while (File("/proc/self/maps").useLines { lines -> lines.any { it.endsWith(pathSuffix) } } != mapped) {
            check(SystemClock.elapsedRealtime() < end) { "Timed out waiting for the public model mapping" }
            SystemClock.sleep(30)
        }
    }

    private fun awaitLocalWorkerRelease() {
        val end = SystemClock.elapsedRealtime() + 5_000
        val completed = CountDownLatch(1)
        while (graph.localModels.worker.submit("qwen3-0-6b", 1_000) { completed.countDown() } == null) {
            check(SystemClock.elapsedRealtime() < end) { "The cancelled request still holds the worker" }
            SystemClock.sleep(80)
        }
        assertTrue(completed.await(1, TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
    }

    private fun <T> onMain(action: () -> T): T {
        var value: Result<T>? = null
        instrumentation.runOnMainSync { value = runCatching(action) }
        return checkNotNull(value).getOrThrow()
    }

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command),
    ).bufferedReader().use { it.readText() }
}
