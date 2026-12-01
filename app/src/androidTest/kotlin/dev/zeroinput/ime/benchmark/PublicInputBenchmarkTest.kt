package dev.zeroinput.ime.benchmark

import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.Debug
import android.os.Looper
import android.os.Handler
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.ParcelFileDescriptor
import android.os.ResultReceiver
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ui.InputEngineStatus
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class PublicInputBenchmarkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val profile get() = args.getString("publicInputHost") ?: "fast"
    private val slow get() = profile == "slow"
    private val trace get() = args.getString("publicInputTrace") == "true"
    private lateinit var panel: ZeroInputView
    private lateinit var host: Messenger
    private val messages = LinkedBlockingQueue<Bundle>()
    private val replies = Messenger(Handler(Looper.getMainLooper()) {
        messages.add(it.data)
        true
    })

    @Test fun replayFixedPublicEdits() {
        assumeTrue(args.getString("publicInputBenchmark") == "true")
        check(profile in setOf("fast", "slow"))
        val taps = args.getString("publicInputTaps")?.toInt() ?: 40
        val holds = args.getString("publicInputHolds")?.toInt() ?: 20
        check(taps in 1..150 && holds in 1..80 && (!trace || taps == 1 && holds == 1))
        withPublicHost {
            repeat(4) { chineseTrial() }
            holdTrial()
            warming = false
            report("config", listOf(if (slow) 1L else 0L, taps.toLong(), holds.toLong(),
                ViewConfiguration.getLongPressTimeout().toLong(), if (onMain { panel.isHardwareAccelerated }) 1L else 0L))
            repeat(taps) { report("chinese", chineseTrial()) }
            repeat(holds) { report("hold", holdTrial()) }
            verifyDeletionAndRejection()
        }
    }

    @Test fun focusLossStopsHeldDeletion() {
        assumeTrue(args.getString("publicInputSessionCheck") == "true")
        withPublicHost {
            prepare(PublicEditorActivity.HOLD)
            val backspace = key(panel.context.getString(dev.zeroinput.ime.ui.R.string.key_backspace))
            val start = down(backspace)
            try {
                await { events(request(PublicEditorActivity.READ)).any { it.kind == PublicEditorActivity.DELETE } }
                selectIme("com.android.inputmethod.latin/.LatinIME")
                await { onMain { !panel.isShown } }
                val stopped = events(request(PublicEditorActivity.READ)).count { it.kind == PublicEditorActivity.DELETE }
                SystemClock.sleep(260)
                assertEquals(stopped, events(request(PublicEditorActivity.READ)).count { it.kind == PublicEditorActivity.DELETE })
            } finally {
                // The input dispatcher may already have cancelled the gesture on the hidden window.
                inject(backspace, start.downTime, MotionEvent.ACTION_CANCEL)
            }
        }
    }

    @Test fun remoteRejectionDoesNotLearn() {
        // Uses a disposable installation, so the public phrase starts with no entries.
        assumeTrue(args.getString("publicLearningProbe") == "true")
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        val settings = graph.settings
        val prior = settings.privacyConfiguration()
        fun terms() = graph.userLexicon.list(InputLanguage.CHINESE).filter { it.value == "你好" }
        fun frequency() = graph.userLexicon.frequenciesFor(listOf("你好"), InputLanguage.CHINESE)["你好"] ?: 0
        fun observe(previous: Int): Int {
            val stop = SystemClock.uptimeMillis() + 2_000
            while (SystemClock.uptimeMillis() < stop && frequency() == previous) SystemClock.sleep(35)
            return frequency()
        }
        check(terms().isEmpty()) { "A fresh public phrase is required" }
        onMain { settings.learningEnabled = true; settings.incognitoMode = false }
        try {
            withPublicHost(allowLearning = true) {
                prepare(reject = true)
                assertEquals(PublicEditorActivity.HAS_COMPOSITION, typeAndSelect())
                val rejected = observe(0)
                prepare()
                assertEquals(PublicEditorActivity.CHINESE_COMMITTED, typeAndSelect())
                val accepted = observe(rejected)
                report("learning", listOf(rejected.toLong(), accepted.toLong()))
                assertEquals("An editor rejection must not reach the learning store", 0, rejected)
                assertEquals(1, accepted)
            }
        } finally {
            terms().forEach { check(graph.userLexicon.remove(it.id)) }
            onMain { settings.learningEnabled = prior.learningEnabled; settings.incognitoMode = prior.incognitoMode }
        }
    }

    private fun typeAndSelect(): Int {
        "nihao".forEach { tap(key(it.toString())) }
        await { onMain { compositionStartsWith("nihao") && candidateBounds() != null } }
        await {
            val reply = request(PublicEditorActivity.READ)
            reply.getInt("state") == PublicEditorActivity.HAS_COMPOSITION &&
                events(reply).count { it.kind == PublicEditorActivity.COMPOSE && it.accepted } >= 5
        }
        // The host has applied the preedit. Let its separate selection callback reach the IME.
        SystemClock.sleep(80)
        instrumentation.waitForIdleSync()
        tap(onMain { checkNotNull(candidateBounds()) })
        return waitForCommit().getInt("state")
    }

    private fun withPublicHost(allowLearning: Boolean = false, run: () -> Unit) {
        startHost(allowLearning)
        try {
            selectIme(instrumentation.targetContext.packageName + "/dev.zeroinput.ime.ZeroInputService")
            awaitPanel()
            run()
        } finally {
            request(PublicEditorActivity.CLOSE)
            selectIme("com.android.inputmethod.latin/.LatinIME")
        }
    }

    private fun selectIme(id: String) {
        val result = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("ime set $id"),
        ).bufferedReader().use { it.readText() }
        check("selected" in result) { "Could not select the benchmark input method" }
    }

    private fun chineseTrial(): List<Long> {
        prepare()
        "niha".forEach { tap(key(it.toString())) }
        await { onMain { compositionStartsWith("niha") } }
        val finalKey = key("o")
        val candidate = FirstCandidateFrame(panel) {
            if (compositionStartsWith("nihao")) candidateBounds() else null
        }
        onMain { panel.viewTreeObserver.addOnPreDrawListener(candidate) }
        return try {
            val finalDown = down(finalKey)
            val (keyUp, frame) = profiled("key") { up(finalKey, finalDown) to candidate.awaitFrame() }
            val commitAt = tap(frame.bounds)
            val reply = waitForCommit()
            val coordinates = events(reply)
            val composed = coordinates.last { it.kind == PublicEditorActivity.COMPOSE && it.accepted }
            val commit = coordinates.single { it.kind == PublicEditorActivity.COMMIT && it.accepted }
            check(reply.getInt("state") == PublicEditorActivity.CHINESE_COMMITTED)
            listOf(frame.completed - keyUp, frame.clickable - keyUp, composed.end - keyUp,
                commit.end - commitAt, composed.end - composed.start, commit.end - commit.start,
                frame.completed - frame.clickable, keyUp - finalDown.at)
        } finally {
            onMain { panel.viewTreeObserver.removeOnPreDrawListener(candidate) }
        }
    }

    private fun holdTrial(): List<Long> {
        prepare(PublicEditorActivity.HOLD)
        val box = key(panel.context.getString(dev.zeroinput.ime.ui.R.string.key_backspace))
        val start = down(box)
        try {
            profiled("hold") { SystemClock.sleep(1_340) }
        } finally {
            up(box, start)
        }
        val capture = events(request(PublicEditorActivity.READ))
        val deletions = capture.filter { it.kind == PublicEditorActivity.DELETE && it.accepted }
        val queries = capture.filter { it.kind == PublicEditorActivity.LOOKUP && it.accepted }
        check(deletions.size in 6..20 && queries.size in deletions.size..deletions.size + 1) {
            "Incomplete held deletion: ${deletions.size} edits, ${queries.size} lookups"
        }
        val accepted = deletions.take(6)
        return listOf(accepted.first().end - start.at, accepted.last().end - start.at,
            deletions.size.toLong(), queries.size.toLong()) +
            accepted.zipWithNext { first, second -> second.end - first.end } +
            queries.take(6).map { it.end - it.start } + accepted.map { it.end - it.start }
    }

    private fun verifyDeletionAndRejection() {
        val backspace = key(panel.context.getString(dev.zeroinput.ime.ui.R.string.key_backspace))
        prepare(PublicEditorActivity.UNICODE)
        for (state in listOf(PublicEditorActivity.FLAG_DELETED, PublicEditorActivity.ACCENT_DELETED,
            PublicEditorActivity.EMOJI_DELETED)) {
            tap(backspace)
            check(request(PublicEditorActivity.READ).getInt("state") == state) { "A public grapheme was split" }
        }
        prepare(PublicEditorActivity.SELECTED)
        tap(backspace)
        check(request(PublicEditorActivity.READ).getInt("state") == PublicEditorActivity.SELECTION_DELETED)
        prepare(reject = true)
        "nihao".forEach { tap(key(it.toString())) }
        await { onMain { compositionStartsWith("nihao") && candidateBounds() != null } }
        tap(onMain { checkNotNull(candidateBounds()) })
        val result = waitForCommit()
        check(result.getInt("state") == PublicEditorActivity.HAS_COMPOSITION)
        check(!events(result).single { it.kind == PublicEditorActivity.COMMIT }.accepted)
    }

    private fun startHost(allowLearning: Boolean) {
        val ready = object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle) { messages.add(resultData) }
        }
        instrumentation.targetContext.startActivity(Intent().setClassName(
            instrumentation.context.packageName, PublicEditorActivity::class.java.name,
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(PublicEditorActivity.READY, ready)
            .putExtra(PublicEditorActivity.LEARNING, allowLearning))
        val response = receive()
        check(response.getInt("pid") != Process.myPid()) { "Public host must cross a process boundary" }
        @Suppress("DEPRECATION")
        host = checkNotNull(response.getParcelable("commands"))
    }

    private fun awaitPanel() {
        await(timeoutMs = 90_000) {
            onMain {
                val shown = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::views)
                    .filterIsInstance<ZeroInputView>().firstOrNull { it.isShown && it.width > 0 }
                if (shown == null) false else {
                    panel = shown
                    if (shown.renderedEngineStatus == InputEngineStatus.READY) true else {
                        val language = shown.context.getString(dev.zeroinput.ime.ui.R.string.key_language)
                        views(shown).filterIsInstance<TextView>().firstOrNull {
                            it.isShown && it.contentDescription == language && it.text == "En"
                        }?.performClick()
                        false
                    }
                }
            }
        }
    }

    private fun prepare(seed: Int = 0, reject: Boolean = false) {
        onMain { panel.onClearCompositionRequested() }
        request(PublicEditorActivity.PREPARE, if (slow) PublicEditorActivity.SLOW else 0, seed, reject)
        instrumentation.waitForIdleSync()
    }

    private fun request(what: Int, profile: Int = 0, seed: Int = 0, reject: Boolean = false): Bundle {
        host.send(Message.obtain(null, what, profile, seed).apply {
            replyTo = replies
            data = Bundle().apply { putBoolean("reject", reject) }
        })
        return receive()
    }

    private fun receive(): Bundle = checkNotNull(messages.poll(5, TimeUnit.SECONDS)) { "Public host did not reply" }

    private fun waitForCommit(): Bundle {
        var reply = Bundle.EMPTY
        await {
            reply = request(PublicEditorActivity.READ)
            events(reply).any { it.kind == PublicEditorActivity.COMMIT }
        }
        return reply
    }

    private fun events(reply: Bundle): List<Event> = checkNotNull(reply.getLongArray("events"))
        .asList().chunked(4).map { Event(it[0], it[1], it[2], it[3] == 1L) }

    private fun key(label: String): Rect = onMain {
        views(panel).filterIsInstance<TextView>().firstNotNullOfOrNull { key ->
            if (key.text == label || key.contentDescription == label) touchBounds(key) else null
        } ?: error("Public key is unavailable")
    }

    private fun candidateBounds(): Rect? = views(panel).filterIsInstance<TextView>().firstNotNullOfOrNull {
        if (it.text == "你好") touchBounds(it) else null
    }

    private fun compositionStartsWith(value: String): Boolean = views(panel).filterIsInstance<TextView>().any {
        it.isShown && it.javaClass.simpleName == "CompositionEditorView" &&
            it.text.toString().filterNot { character -> character == ' ' || character == '\'' }.startsWith(value)
    }

    private fun touchBounds(view: View): Rect? {
        val rect = Rect()
        if (!view.isShown || !view.isEnabled || !view.isClickable || !view.getGlobalVisibleRect(rect)) return null
        val location = IntArray(2)
        view.rootView.getLocationOnScreen(location)
        rect.offset(location[0], location[1])
        return rect.takeIf { it.width() >= 8 && it.height() >= 8 }
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup && view.isShown) {
            for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
        }
    }

    private fun tap(box: Rect): Long = up(box, down(box))

    private fun down(box: Rect): Touch = Touch(SystemClock.uptimeMillis(), System.nanoTime()).also {
        check(inject(box, it.downTime, MotionEvent.ACTION_DOWN))
    }

    private fun up(box: Rect, start: Touch): Long = System.nanoTime().also {
        check(inject(box, start.downTime, MotionEvent.ACTION_UP))
    }

    private fun inject(box: Rect, downTime: Long, action: Int): Boolean {
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action,
            box.exactCenterX(), box.exactCenterY(), 0)
        try {
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            return instrumentation.uiAutomation.injectInputEvent(event, true)
        } finally { event.recycle() }
    }

    private fun <T> onMain(block: () -> T): T {
        var outcome: Result<T>? = null
        instrumentation.runOnMainSync { outcome = runCatching(block) }
        return checkNotNull(outcome).getOrThrow()
    }

    private fun await(timeoutMs: Long = 3_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (!condition()) {
            check(SystemClock.uptimeMillis() < deadline) { "Public keyboard frame or composition was unavailable" }
            SystemClock.sleep(15)
        }
    }

    private fun report(metric: String, values: List<Long>) = instrumentation.sendStatus(0, Bundle().apply {
        putString("p2_$metric", values.joinToString(","))
    })

    private var warming = true

    private fun <T> profiled(name: String, operation: () -> T): T {
        if (!trace || warming) return operation()
        val destination = instrumentation.targetContext.filesDir.resolve("p2-$profile-$name.trace")
        Debug.startMethodTracing(destination.absolutePath, 32 * 1024 * 1024)
        return try { operation() } finally { Debug.stopMethodTracing() }
    }

    private data class Touch(val downTime: Long, val at: Long)
    private data class Event(val kind: Long, val start: Long, val end: Long, val accepted: Boolean)
}

private class FirstCandidateFrame(private val panel: View, private val candidate: () -> Rect?) :
    ViewTreeObserver.OnPreDrawListener {
    private val frames = LinkedBlockingQueue<Frame>(1)

    override fun onPreDraw(): Boolean {
        val bounds = candidate() ?: return true
        val tree = panel.viewTreeObserver
        tree.removeOnPreDrawListener(this)
        val ready = System.nanoTime()
        val complete = Runnable { frames.add(Frame(bounds, ready, System.nanoTime())) }
        if (panel.isHardwareAccelerated) tree.registerFrameCommitCallback(complete)
        else tree.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
            private var seen = false
            override fun onDraw() {
                if (seen) return
                seen = true
                // Run after the software traversal; listener removal during onDraw is invalid.
                panel.handler.post { tree.removeOnDrawListener(this); complete.run() }
            }
        })
        return true
    }

    fun awaitFrame(): Frame = checkNotNull(frames.poll(3, TimeUnit.SECONDS)) { "Public candidate frame did not draw" }

    data class Frame(val bounds: Rect, val clickable: Long, val completed: Long)
}
