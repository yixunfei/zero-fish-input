package dev.zeroinput.ime.textstego

import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ZeroInputService
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.testing.InputFixtureActivity
import dev.zeroinput.ime.ui.InputEngineStatus
import dev.zeroinput.ime.ui.R as UiR
import dev.zeroinput.ime.ui.StegoPanelView
import dev.zeroinput.ime.ui.ZeroInputView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertSame
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class StegoPanelBenchmarkTest {
    @Test fun captureFirstOpenAndRepeatedOpen() = withPublicEditor {
        repeat(20) { index ->
            val keyboard = recreateInputView()
            reportOpen("first_open", index, keyboard)
        }
        val keyboard = recreateInputView()
        val initialCount = onMain { panelCount(keyboard) }
        var firstPanel: StegoPanelView? = null
        repeat(20) { index ->
            val panel = reportOpen("reopen", index, keyboard)
            if (index == 0) firstPanel = panel else assertSame(firstPanel, panel)
        }
        report("reopen_instances", "initial_panel_count=$initialCount,unique_open_panel_count=1")
    }

    @Test fun captureVisibleAndHiddenMemory() = withPublicEditor { activity ->
        val index = androidx.test.platform.app.InstrumentationRegistry.getArguments()
            .getString("publicStegoMemoryTrial")?.toInt()?.minus(1) ?: error("Missing memory trial index")
        check(index in 0..4)
        val keyboard = recreateInputView()
        memory("ordinary", index, keyboard)
        onMain { open(keyboard) }
        memory("first_open", index, keyboard)
        onMain { keyboard.returnToKeyboard() }
        memory("first_close", index, keyboard)
        repeat(19) {
            onMain { open(keyboard) }
            onMain { keyboard.returnToKeyboard() }
        }
        memory("last_close", index, keyboard)
        onMain {
            activity.getSystemService(InputMethodManager::class.java)
                .hideSoftInputFromWindow(activity.editor.windowToken, 0)
        }
        Device.await("Keyboard must be hidden for the idle snapshot") { onMain { !keyboard.isShown } }
        memory("hidden", index, keyboard, settle = 300_000)
    }

    private fun reportOpen(kind: String, index: Int, keyboard: ZeroInputView): StegoPanelView {
        val observed = CountDownLatch(1)
        var result: Result<StegoPanelView>? = null
        var start = 0L
        val initial = onMain {
            check(keyboard.isHardwareAccelerated)
            val count = panelCount(keyboard)
            keyboard.viewTreeObserver.registerFrameCommitCallback {
                val frame = System.nanoTime() - start
                keyboard.post {
                    try {
                        result = runCatching {
                            val panel = keyboard.textStegoPanel
                            check(panel.isShown && panel.width > 0 && panel.height > 0)
                            val close = control(panel, UiR.string.stego_close)
                            val interactive = System.nanoTime() - start
                            check(close.isEnabled && close.isClickable && close.getGlobalVisibleRect(Rect()))
                            check(frame > 0 && interactive >= frame && panelCount(keyboard) == 1)
                            report(kind, "trial=${index + 1},frame_us=${frame / 1_000}," +
                                "interactive_us=${interactive / 1_000},ordinary_panel_count=$count")
                            panel
                        }
                    } finally {
                        observed.countDown()
                    }
                }
            }
            val button = entry(keyboard)
            start = System.nanoTime()
            check(button.performClick() && keyboard.isTextStegoOpen)
            count
        }
        check(observed.await(15, TimeUnit.SECONDS)) { "Stego frame did not commit" }
        val panel = checkNotNull(result).getOrThrow()
        onMain {
            keyboard.returnToKeyboard()
            check(!keyboard.isTextStegoOpen && !panel.isShown && panelCount(keyboard) == 1)
            check(initial in 0..1)
        }
        return panel
    }

    private fun memory(kind: String, index: Int, keyboard: ZeroInputView, settle: Long = 5_000) {
        SystemClock.sleep(settle)
        val visible = onMain { keyboard.isShown }
        check(visible == (kind != "hidden"))
        val status = onMain {
            check(keyboard.isTextStegoOpen == (kind == "first_open"))
            keyboard.renderedEngineStatus.name
        }
        val runtime = (Device.context.applicationContext as ZeroInputApplication).graph.rime.runtime.state.name
        check(runtime == "READY")
        val pid = Process.myPid()
        val dump = Device.shell("dumpsys meminfo $pid")
        val pss = checkNotNull(Regex("(?m)^\\s*TOTAL:\\s+(\\d+)").find(dump)).groupValues[1]
        fun heap(label: String): String = dump.lineSequence().first { it.trimStart().startsWith("$label ") }
            .trim().split(Regex("\\s+")).let { it[it.size - 2] }
        val proc = Device.shell("run-as ${Device.context.packageName} cat /proc/$pid/status")
        val threads = checkNotNull(Regex("(?m)^Threads:\\s+(\\d+)").find(proc)).groupValues[1]
        report("memory_$kind", "trial=${index + 1},pss_kib=$pss,java_heap_alloc_kib=${heap("Dalvik Heap")}," +
            "native_heap_alloc_kib=${heap("Native Heap")},threads=$threads,engine_status=$status,runtime_state=$runtime,settle_ms=$settle")
    }

    private fun open(keyboard: ZeroInputView) {
        check(entry(keyboard).performClick() && keyboard.isTextStegoOpen)
    }

    private fun entry(keyboard: ZeroInputView): View {
        val description = keyboard.context.getString(UiR.string.stego_open)
        return descendants(keyboard).first { it.isShown && it.contentDescription == description }
    }

    private fun control(panel: StegoPanelView, label: Int): TextView {
        val text = panel.context.getString(label)
        return descendants(panel).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == text }
    }

    private fun recreateInputView(): ZeroInputView {
        val previous = awaitReadyInputView()
        onMain {
            var context = previous.context
            while (context is ContextWrapper && context !is ZeroInputService) context = context.baseContext
            val service = context as ZeroInputService
            service.setInputView(service.onCreateInputView())
        }
        return awaitReadyInputView(excluding = previous)
    }

    private fun awaitReadyInputView(excluding: ZeroInputView? = null): ZeroInputView {
        // Complete the live input session handoff before replacing its view.
        val deadline = SystemClock.elapsedRealtime() + 45_000
        do {
            val fresh = onMain {
                findKeyboard()?.takeIf {
                    it !== excluding && it.isLaidOut && it.renderedEngineStatus == InputEngineStatus.READY
                }
            }
            if (fresh != null) return fresh
            SystemClock.sleep(25)
        } while (SystemClock.elapsedRealtime() < deadline)
        val last = onMain { findKeyboard()?.renderedEngineStatus }
        error("New input view did not attach and become ready: status=$last")
    }

    private fun withPublicEditor(measure: (InputFixtureActivity) -> Unit) {
        assumeTrue("Explicit public benchmark run required",
            androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("publicStegoBenchmark") == "true")
        check(Device.shell("getprop ro.kernel.qemu").trim() == "1")
        val original = Device.shell("settings get secure default_input_method").trim()
        val method = "${Device.context.packageName}/dev.zeroinput.ime.ZeroInputService"
        val intent = Intent(Device.context, InputFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("ordinary_fixture", true)
        var activity: InputFixtureActivity? = null
        try {
            check("selected" in Device.shell("ime set $method"), { "Could not select public benchmark IME" })
            activity = Device.instrumentation.startActivitySync(intent) as InputFixtureActivity
            Device.showFixtureKeyboard(activity)
            measure(activity)
        } finally {
            activity?.let { onMain { it.finish() } }
            if (original.isNotBlank() && original != "null") Device.shell("ime set $original")
        }
    }

    private fun findKeyboard() = WindowInspector.getGlobalWindowViews().asSequence()
        .flatMap { descendants(it) }.filterIsInstance<ZeroInputView>().firstOrNull { it.isShown }

    private fun panelCount(keyboard: ZeroInputView) = descendants(keyboard).count { it is StegoPanelView }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun report(case: String, value: String) {
        Device.instrumentation.sendStatus(0, Bundle().apply { putString("stego_benchmark", "case=$case,$value") })
    }

    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        Device.onMain { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }
}
