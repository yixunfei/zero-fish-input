package dev.zeroinput.ime

import android.content.Intent
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.testing.InputFixtureActivity
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.InputLanguage
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class InputPipelineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun delayedPreparationPreservesFirstLetterAcrossNativeHandoff() {
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        val settings = graph.settings
        val originalOptions = settings.chineseInputOptions
        val originalPack = settings.lastLanguagePackKey
        val originalMethod = shell("settings get secure default_input_method").trim()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blocker = graph.engineExecutor.submit {
            entered.countDown()
            check(release.await(30, TimeUnit.SECONDS))
        }
        var activity: InputFixtureActivity? = null
        try {
            assertTrue(entered.await(30, TimeUnit.SECONDS))
            onMain {
                settings.chineseInputOptions = ChineseInputOptions()
                settings.lastLanguagePackKey = null
            }
            val method = "dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService"
            shell("ime enable $method")
            shell("ime set $method")
            activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as InputFixtureActivity
            val panel = awaitPanel()
            instrumentation.waitForIdleSync()
            onMain {
                val languageAction = panel.context.getString(dev.zeroinput.ime.ui.R.string.key_language)
                if (descendants(panel).filterIsInstance<android.widget.TextView>().any {
                    it.isShown && it.contentDescription == languageAction && it.text.toString() == "En"
                }) panel.onKeyboardAction(KeyboardAction.SwitchLanguage)
            }
            instrumentation.waitForIdleSync()
            onMain {
                org.junit.Assert.assertEquals(dev.zeroinput.ime.ui.InputEngineStatus.PREPARING, panel.renderedEngineStatus)
                sendKey(panel, "n")
            }
            instrumentation.waitForIdleSync()
            onMain {
                org.junit.Assert.assertEquals("n", activity.editor.text.toString())
                org.junit.Assert.assertEquals(0, android.view.inputmethod.BaseInputConnection.getComposingSpanStart(activity.editor.text))
            }
            release.countDown()
            blocker.get(5, TimeUnit.SECONDS)
            awaitReady(panel)
            onMain {
                org.junit.Assert.assertEquals("n", activity.editor.text.toString())
                org.junit.Assert.assertEquals(0, android.view.inputmethod.BaseInputConnection.getComposingSpanStart(activity.editor.text))
                "ihao".forEach { sendKey(panel, it.toString()) }
                panel.onKeyboardAction(KeyboardAction.Space)
            }
            instrumentation.waitForIdleSync()
            onMain { org.junit.Assert.assertEquals("你好", activity.editor.text.toString()) }
        } finally {
            release.countDown()
            blocker.cancel(true)
            activity?.let { onMain { it.finish() } }
            if (originalMethod.isNotBlank() && originalMethod != "null") shell("ime set $originalMethod")
            onMain {
                settings.chineseInputOptions = originalOptions
                settings.lastLanguagePackKey = originalPack
            }
        }
    }

    @Test
    fun realInputWindowLatencyUsesOnlyPublicFixtures() {
        val originalMethod = shell("settings get secure default_input_method").trim()
        val settings = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph.settings
        val originalOptions = settings.chineseInputOptions
        val originalPack = settings.lastLanguagePackKey
        val method = "dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService"
        var activity: InputFixtureActivity? = null
        try {
            onMain {
                settings.chineseInputOptions = ChineseInputOptions()
                settings.lastLanguagePackKey = null
            }
            shell("ime enable $method")
            shell("ime set $method")
            activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as InputFixtureActivity
            val panel = awaitPanel()
            onMain {
                val languageAction = panel.context.getString(dev.zeroinput.ime.ui.R.string.key_language)
                if (descendants(panel).filterIsInstance<android.widget.TextView>().any {
                    it.isShown && it.contentDescription == languageAction && it.text.toString() == "En"
                }) panel.onKeyboardAction(dev.zeroinput.ime.ui.KeyboardAction.SwitchLanguage)
            }
            awaitReady(panel)
            val dispatch = mutableListOf<Long>()
            val editorTimes = mutableListOf<Long>()
            val frames = mutableListOf<Long>()
            val arguments = InstrumentationRegistry.getArguments()
            val dispatchCpu = if (arguments.getString("publicKeyCpuProbe") == "true") mutableListOf<Long>() else null
            val rounds = arguments.getString("publicKeyRounds")
                ?.toInt()?.also { require(it in 1..100) } ?: 3
            repeat(rounds) {
                for (key in "nihaozhongguoshijie") {
                    measureKey(panel, activity, key.toString(), dispatch, editorTimes, frames, dispatchCpu)
                }
                onMain { panel.onClearCompositionRequested() }
            }
            report("dispatch", dispatch)
            report("editor", editorTimes)
            report("frame", frames)
            dispatchCpu?.let { report("dispatch_cpu", it) }
            verifyBurst(panel, activity, "nihao".map(Char::toString), "rime-full", KeyboardAction.Space, "你好")
            verifyBurst(panel, activity, "da".map(Char::toString), "rime-raw", KeyboardAction.Enter, "da")
            verifyReconversion(panel, activity)
            verifyLanguageAndNumberHandoff(panel, activity)
            onMain { panel.onLayoutSwitchRequested() }
            awaitReady(panel)
            instrumentation.waitForIdleSync()
            verifyBurst(panel, activity, listOf("6 MNO", "4 GHI", "4 GHI", "2 ABC", "6 MNO"),
                "rime-nine", KeyboardAction.Space, "你好")
        } finally {
            activity?.let { onMain { it.finish() } }
            if (originalMethod.isNotBlank() && originalMethod != "null") shell("ime set $originalMethod")
            onMain {
                settings.chineseInputOptions = originalOptions
                settings.lastLanguagePackKey = originalPack
            }
        }
    }

    /** The tester selects the Debug IME. Only the disposable emulator can start in English. */
    internal fun compareLocalTyping(emulatorFixture: Boolean, withGeneration: (() -> Unit) -> Unit) {
        val method = "dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService"
        check(shell("settings get secure default_input_method").trim() == method)
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InputFixtureActivity::class.java)
            .putExtra("ordinary_fixture", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as InputFixtureActivity
        try {
            val panel = awaitPanel()
            val settings = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph.settings
            // Wait for Android to bind the editor and restore its initial language subtype.
            val manager = activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            val deadline = SystemClock.uptimeMillis() + 10_000
            var bound = false
            while (!bound) {
                check(SystemClock.uptimeMillis() < deadline)
                onMain { bound = activity.hasWindowFocus() && manager.isActive(activity.editor) }
                if (!bound) SystemClock.sleep(50)
            }
            instrumentation.waitForIdleSync()
            onMain {
                if (settings.lastLanguage != InputLanguage.CHINESE) {
                    check(emulatorFixture) { "Select Chinese full Pinyin first" }
                    panel.onKeyboardAction(KeyboardAction.SwitchLanguage)
                }
            }
            awaitReady(panel)
            val keys = "nihaozhongguoshijie"
            val results = linkedMapOf<String, List<Long>>()
            fun sample(stage: String, rounds: Int) {
                val dispatch = mutableListOf<Long>()
                val editor = mutableListOf<Long>()
                val frame = mutableListOf<Long>()
                val cpu = mutableListOf<Long>()
                repeat(rounds) {
                    onMain {
                        check(activity.hasWindowFocus() && panel.isShown && !panel.isAiOpen)
                        check(activity.editor.text.isEmpty())
                    }
                    for (key in keys) {
                        measureKey(panel, activity, key.toString(), dispatch, editor, frame, cpu)
                    }
                    instrumentation.waitForIdleSync()
                    onMain {
                        val text = activity.editor.text
                        check(android.view.inputmethod.BaseInputConnection.getComposingSpanStart(text) == 0)
                        check(text.toString().filterNot { it == ' ' || it == '\'' } == keys)
                        panel.onClearCompositionRequested()
                    }
                    instrumentation.waitForIdleSync()
                    onMain { check(activity.editor.text.isEmpty() && panel.isShown && activity.hasWindowFocus()) }
                }
                check(listOf(dispatch, editor, frame, cpu).all { it.size == keys.length * rounds })
                results["${stage}_dispatch"] = dispatch
                results["${stage}_editor"] = editor
                results["${stage}_frame"] = frame
                results["${stage}_cpu"] = cpu
            }
            sample("warmup", 1)
            results.clear()
            sample("before", 3)
            withGeneration { sample("active", 3) }
            sample("after", 3)
            results.forEach { (name, values) -> report("typing_$name", values) }
        } finally {
            onMain { activity.finish() }
        }
    }

    private fun measureKey(panel: ZeroInputView, activity: InputFixtureActivity, label: String,
        dispatch: MutableList<Long>, editors: MutableList<Long>, frames: MutableList<Long>,
        dispatchCpu: MutableList<Long>?) {
        val edited = CountDownLatch(1)
        val framed = CountDownLatch(1)
        val start = AtomicLong()
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, offset: Int, before: Int, count: Int) {
                if (edited.count == 0L) return
                editors += System.nanoTime() - start.get()
                edited.countDown()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        }
        onMain {
            activity.editor.addTextChangedListener(watcher)
            val cpuStart = if (dispatchCpu != null) Debug.threadCpuTimeNanos() else 0L
            start.set(System.nanoTime())
            sendKey(panel, label)
            dispatch += System.nanoTime() - start.get()
            if (dispatchCpu != null) dispatchCpu += Debug.threadCpuTimeNanos() - cpuStart
            Choreographer.getInstance().postFrameCallback {
                frames += System.nanoTime() - start.get()
                framed.countDown()
            }
        }
        assertTrue("A fixture key must reach the editor", edited.await(2, TimeUnit.SECONDS))
        assertTrue("A fixture key must reach a frame", framed.await(2, TimeUnit.SECONDS))
        onMain { activity.editor.removeTextChangedListener(watcher) }
    }

    private fun verifyReconversion(panel: ZeroInputView, activity: InputFixtureActivity) {
        var expected = ""
        onMain {
            expected = activity.editor.text.toString() + "你好"
            "nihao".forEach { sendKey(panel, it.toString()) }
            panel.onKeyboardAction(KeyboardAction.Space)
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertTrue(activity.editor.text.toString() == expected)
            val label = panel.context.getString(dev.zeroinput.ime.ui.R.string.reconvert_last_word)
            val action = descendants(panel).firstOrNull { it.isShown && it.contentDescription == label }
            if (action != null) action.performClick() else {
                val more = panel.context.getString(dev.zeroinput.ime.ui.R.string.keyboard_tools)
                descendants(panel).first { it.isShown && it.contentDescription == more }.performClick()
                descendants(panel).first { it.isShown && it.contentDescription == label }.performClick()
            }
        }
        instrumentation.waitForIdleSync()
        onMain {
            val label = panel.context.getString(dev.zeroinput.ime.ui.R.string.reconvert_last_word)
            val item = WindowInspector.getGlobalWindowViews().flatMap(::descendants)
                .filterIsInstance<android.widget.TextView>().firstOrNull { it.isShown && it.text.toString() == label }
            if (item != null) {
                var row: View = item
                while (row.parent is View && row.parent !is android.widget.AdapterView<*>) {
                    row = row.parent as View
                }
                val list = row.parent as android.widget.AdapterView<*>
                val position = list.getPositionForView(row)
                assertTrue(position != android.widget.AdapterView.INVALID_POSITION)
                list.performItemClick(row, position, list.getItemIdAtPosition(position))
            }
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertTrue(android.view.inputmethod.BaseInputConnection.getComposingSpanStart(activity.editor.text) == expected.length - 2)
            panel.onKeyboardAction(KeyboardAction.Space)
        }
        instrumentation.waitForIdleSync()
        onMain { assertTrue(activity.editor.text.toString() == expected) }
    }

    private fun verifyLanguageAndNumberHandoff(panel: ZeroInputView, activity: InputFixtureActivity) {
        var prefix = ""
        onMain {
            if (panel.canNavigateBack) panel.navigateBack()
            prefix = activity.editor.text.toString()
            "nihao".forEach { sendKey(panel, it.toString()) }
            sendKey(panel, panel.context.getString(dev.zeroinput.ime.ui.R.string.key_language))
        }
        instrumentation.waitForIdleSync()
        onMain {
            org.junit.Assert.assertEquals(prefix + "nihao", activity.editor.text.toString())
            org.junit.Assert.assertEquals(-1, android.view.inputmethod.BaseInputConnection.getComposingSpanStart(activity.editor.text))
            "hel".forEach { sendKey(panel, it.toString()) }
            sendKey(panel, panel.context.getString(dev.zeroinput.ime.ui.R.string.key_language))
        }
        awaitReady(panel)
        instrumentation.waitForIdleSync()
        onMain {
            org.junit.Assert.assertEquals(prefix + "nihaohel", activity.editor.text.toString())
            org.junit.Assert.assertEquals(-1, android.view.inputmethod.BaseInputConnection.getComposingSpanStart(activity.editor.text))
            "nihao".forEach { sendKey(panel, it.toString()) }
            sendKey(panel, panel.context.getString(dev.zeroinput.ime.ui.R.string.key_symbols))
        }
        instrumentation.waitForIdleSync()
        onMain {
            descendants(panel).first { it.isShown && it.contentDescription == panel.context.getString(dev.zeroinput.ime.ui.R.string.key_numbers) }
                .performClick()
        }
        instrumentation.waitForIdleSync()
        onMain { sendKey(panel, "1"); sendKey(panel, "2"); assertTrue(panel.navigateBack()) }
        instrumentation.waitForIdleSync()
        onMain {
            org.junit.Assert.assertEquals(prefix + "nihaohel你好12", activity.editor.text.toString())
            org.junit.Assert.assertEquals(-1, android.view.inputmethod.BaseInputConnection.getComposingSpanStart(activity.editor.text))
            assertTrue(descendants(panel).any { it.isShown && it is android.widget.TextView &&
                it.text.toString() == "中" && it.contentDescription == panel.context.getString(dev.zeroinput.ime.ui.R.string.key_language) })
        }
    }

    private fun verifyBurst(panel: ZeroInputView, activity: InputFixtureActivity, labels: List<String>,
        phase: String, commit: KeyboardAction, term: String) {
        var expected = ""
        val completed = CountDownLatch(1)
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun afterTextChanged(s: Editable?) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (s.toString() == expected) completed.countDown()
            }
        }
        onMain {
            // Replacing the editor's Editable would invalidate its InputConnection before this burst.
            expected = activity.editor.text.toString() + term.repeat(10)
            activity.editor.addTextChangedListener(watcher)
            repeat(10) {
                labels.forEach { sendKey(panel, it) }
                panel.onKeyboardAction(commit)
            }
        }
        val delivered = completed.await(3, TimeUnit.SECONDS)
        onMain {
            val output = activity.editor.text.toString()
            activity.editor.removeTextChangedListener(watcher)
            assertTrue("Rapid burst must commit every fixture phrase: $phase, length=${output.length}", delivered && output == expected)
        }
    }

    private fun sendKey(panel: ZeroInputView, label: String) {
        val key = descendants(panel).first { it.isShown && (it.contentDescription?.toString() == label ||
            (it is android.widget.TextView && it.text.toString() == label)) }
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, time, action, key.width / 2f, key.height / 2f, 0)
            key.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    private fun awaitPanel(): ZeroInputView {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            var panel: ZeroInputView? = null
            onMain { panel = WindowInspector.getGlobalWindowViews().flatMap(::descendants)
                .filterIsInstance<ZeroInputView>().firstOrNull { it.isShown } }
            panel?.let { return it }
            SystemClock.sleep(100)
        }
        error("Input fixture keyboard did not open")
    }

    private fun awaitReady(panel: ZeroInputView) {
        val deadline = SystemClock.uptimeMillis() + 60_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            onMain { ready = panel.renderedEngineStatus == dev.zeroinput.ime.ui.InputEngineStatus.READY }
            if (ready) return
            SystemClock.sleep(100)
        }
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        var diagnostic = ""
        onMain {
            diagnostic = "runtime=${graph.rime.runtime.state.name}, view=${panel.renderedEngineStatus}, " +
                "attached=${panel.isAttachedToWindow}, shown=${panel.isShown}, language=${graph.settings.lastLanguage}"
        }
        error("Input fixture engine was not ready: $diagnostic")
    }

    private fun report(prefix: String, samples: List<Long>) {
        val values = samples.sorted()
        if (InstrumentationRegistry.getArguments().containsKey("publicKeyRounds")) {
            samples.chunked(100).forEach { batch ->
                instrumentation.sendStatus(0, Bundle().apply {
                    putString("${prefix}_samples_us", batch.joinToString(",") { (it / 1000).toString() })
                })
            }
        }
        instrumentation.sendStatus(0, Bundle().apply {
            putString("${prefix}_p50_us", (values[values.size / 2] / 1000).toString())
            putString("${prefix}_p95_us", (values[values.size * 95 / 100] / 1000).toString())
            putString("${prefix}_max_us", (values.last() / 1000).toString())
        })
    }

    private fun descendants(view: View): List<View> = if (view is ViewGroup) {
        listOf(view) + (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
    } else listOf(view)

    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }

    private fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { reader -> reader.readText() }
    }
}
